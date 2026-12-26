package com.example.vod.worker.consumer;

import com.example.vod.common.domain.media.Media;
import com.example.vod.common.domain.media.MediaMapper;
import com.example.vod.common.domain.media.MediaStatus;
import com.example.vod.common.domain.media.MediaTask;
import com.example.vod.common.domain.media.MediaTaskMapper;
import com.example.vod.common.domain.media.MediaTaskStatus;
import com.example.vod.common.domain.media.SplitRule;
import com.example.vod.common.domain.media.TaskDeadLetter;
import com.example.vod.common.domain.media.TaskDeadLetterMapper;
import com.example.vod.common.messaging.DocumentSplitTaskMessage;
import com.example.vod.common.messaging.TaskRetry;
import com.example.vod.common.storage.MinioStorage;
import com.example.vod.common.storage.ObjectKeys;
import com.example.vod.worker.callback.CallbackNotifier;
import com.example.vod.worker.callback.CallbackPayload;
import com.example.vod.worker.config.WorkerProperties;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DocumentSplitConsumerTest {

    @TempDir
    Path tempDir;

    private MediaMapper mediaMapper;
    private MediaTaskMapper mediaTaskMapper;
    private TaskDeadLetterMapper deadLetterMapper;
    private MinioStorage minioStorage;
    private CallbackNotifier callbackNotifier;
    private RabbitTemplate rabbitTemplate;
    private DocumentSplitConsumer consumer;
    private Channel channel;

    @BeforeEach
    void setUp() {
        mediaMapper = mock(MediaMapper.class);
        mediaTaskMapper = mock(MediaTaskMapper.class);
        deadLetterMapper = mock(TaskDeadLetterMapper.class);
        minioStorage = mock(MinioStorage.class);
        callbackNotifier = mock(CallbackNotifier.class);
        rabbitTemplate = mock(RabbitTemplate.class);
        channel = mock(Channel.class);
        WorkerProperties props = new WorkerProperties(tempDir.toString(), 3, 21600, 1);
        TaskRetrySupport retrySupport = new TaskRetrySupport(rabbitTemplate, deadLetterMapper, mediaTaskMapper);
        consumer = new DocumentSplitConsumer(
                mediaMapper, mediaTaskMapper, minioStorage, props, callbackNotifier, retrySupport);
    }

    @Test
    void shouldWriteChaptersAndFinishParent() throws Exception {
        String sourceId = "doc-ok";
        Long taskId = 9L;
        MediaTask task = pendingTask(taskId, sourceId);
        when(mediaTaskMapper.findById(taskId)).thenReturn(task);
        Media parent = new Media();
        parent.setFileId(sourceId);
        parent.setAppId("bookstore");
        when(mediaMapper.findByFileId(sourceId)).thenReturn(parent);

        String md = """
                ## 持久化
                a
                ## 复制
                b
                ## 集群
                c
                """;
        stubDownload(ObjectKeys.raw(sourceId, "bin"), md);

        DocumentSplitTaskMessage message = new DocumentSplitTaskMessage(
                sourceId, 1L, ObjectKeys.raw(sourceId, "bin"), taskId, SplitRule.MARKDOWN);

        consumer.onMessage(message, 1L, channel);

        ArgumentCaptor<Media> mediaCaptor = ArgumentCaptor.forClass(Media.class);
        verify(mediaMapper, times(3)).insert(mediaCaptor.capture());
        List<Media> chapters = mediaCaptor.getAllValues();
        assertEquals(1, chapters.get(0).getChapterNo());
        assertEquals("持久化", chapters.get(0).getFilename());
        assertEquals(ObjectKeys.chapter(sourceId, 1), chapters.get(0).getObjectKey());
        assertEquals(sourceId, chapters.get(0).getParentFileId());
        assertTrue(chapters.get(0).getPageCount() > 0);

        verify(minioStorage).uploadFile(eq(ObjectKeys.chapter(sourceId, 1)), any(Path.class), anyString());
        verify(minioStorage).uploadFile(eq(ObjectKeys.chapter(sourceId, 2)), any(Path.class), anyString());
        verify(minioStorage).uploadFile(eq(ObjectKeys.chapter(sourceId, 3)), any(Path.class), anyString());
        verify(mediaMapper).updateStatus(sourceId, MediaStatus.FINISHED);
        verify(mediaTaskMapper).updateFinished(taskId, MediaTaskStatus.SUCCESS, null);
        verify(callbackNotifier).notifyAsync(any(CallbackPayload.class));
        verify(channel).basicAck(1L, false);
        verify(rabbitTemplate, never()).convertAndSend(anyString(), anyString(), any(DocumentSplitTaskMessage.class));
    }

    @Test
    void shouldParkWithoutRetryWhenNoHeading() throws Exception {
        String sourceId = "doc-empty";
        Long taskId = 11L;
        when(mediaTaskMapper.findById(taskId)).thenReturn(pendingTask(taskId, sourceId));
        stubDownload(ObjectKeys.raw(sourceId, "bin"), "没有标题的正文");

        DocumentSplitTaskMessage message = new DocumentSplitTaskMessage(
                sourceId, 1L, ObjectKeys.raw(sourceId, "bin"), taskId, SplitRule.MARKDOWN);

        consumer.onMessage(message, 2L, channel);

        verify(mediaMapper, never()).insert(any());
        verify(mediaMapper).updateFailed(eq(sourceId), eq(MediaStatus.FAILED), anyString());
        verify(mediaTaskMapper).updateFinished(eq(taskId), eq(MediaTaskStatus.FAILED), anyString());
        verify(minioStorage).removePrefix(ObjectKeys.chapterPrefix(sourceId));
        verify(mediaMapper).deleteByParentFileId(sourceId);
        verify(deadLetterMapper).upsert(any(TaskDeadLetter.class));
        verify(rabbitTemplate).convertAndSend(
                TaskRetry.DEAD_EXCHANGE, TaskRetry.Pipeline.DOCUMENT_SPLIT.dlqRoutingKey(), message);
        verify(rabbitTemplate, never()).convertAndSend(
                eq(TaskRetry.EXCHANGE_NAME), anyString(), any(DocumentSplitTaskMessage.class));
        verify(callbackNotifier).notifyAsync(any(CallbackPayload.class));
        verify(channel).basicAck(2L, false);
    }

    @Test
    void firstDownloadFailureWaitsFiveSecondsThenAcks() throws Exception {
        String sourceId = "doc-retry";
        Long taskId = 12L;
        when(mediaTaskMapper.findById(taskId)).thenReturn(pendingTask(taskId, sourceId));
        doThrow(new RuntimeException("download failed"))
                .when(minioStorage).download(eq(ObjectKeys.raw(sourceId, "bin")), any(Path.class));

        DocumentSplitTaskMessage message = new DocumentSplitTaskMessage(
                sourceId, 1L, ObjectKeys.raw(sourceId, "bin"), taskId, SplitRule.MARKDOWN);

        consumer.onMessage(message, 3L, channel);

        verify(mediaMapper).updateFailed(eq(sourceId), eq(MediaStatus.PROCESSING), anyString());
        verify(mediaTaskMapper).updateRetryWait(eq(taskId), eq(MediaTaskStatus.PENDING), anyString());
        verify(rabbitTemplate).convertAndSend(
                TaskRetry.EXCHANGE_NAME,
                TaskRetry.routingKey(TaskRetry.Pipeline.DOCUMENT_SPLIT, 1),
                message);
        verify(callbackNotifier, never()).notifyAsync(any());
        verify(deadLetterMapper, never()).upsert(any());
        verify(channel).basicAck(3L, false);
    }

    @Test
    void exhaustedDownloadFailureParksDeadLetter() throws Exception {
        String sourceId = "doc-dlq";
        Long taskId = 13L;
        MediaTask task = pendingTask(taskId, sourceId);
        task.setAttempt(2);
        when(mediaTaskMapper.findById(taskId)).thenReturn(task);
        doThrow(new RuntimeException("download failed"))
                .when(minioStorage).download(eq(ObjectKeys.raw(sourceId, "bin")), any(Path.class));

        DocumentSplitTaskMessage message = new DocumentSplitTaskMessage(
                sourceId, 1L, ObjectKeys.raw(sourceId, "bin"), taskId, SplitRule.MARKDOWN);

        consumer.onMessage(message, 4L, channel);

        verify(rabbitTemplate, never()).convertAndSend(
                eq(TaskRetry.EXCHANGE_NAME), anyString(), any(DocumentSplitTaskMessage.class));
        verify(rabbitTemplate).convertAndSend(
                TaskRetry.DEAD_EXCHANGE, TaskRetry.Pipeline.DOCUMENT_SPLIT.dlqRoutingKey(), message);
        verify(deadLetterMapper).upsert(any(TaskDeadLetter.class));
        verify(callbackNotifier).notifyAsync(any(CallbackPayload.class));
        verify(channel).basicAck(4L, false);
    }

    private static MediaTask pendingTask(Long taskId, String fileId) {
        MediaTask task = new MediaTask();
        task.setId(taskId);
        task.setFileId(fileId);
        task.setAttempt(0);
        return task;
    }

    private void stubDownload(String objectKey, String content) {
        doAnswer(invocation -> {
            Path local = invocation.getArgument(1);
            Files.createDirectories(local.getParent());
            Files.writeString(local, content, StandardCharsets.UTF_8);
            return null;
        }).when(minioStorage).download(eq(objectKey), any(Path.class));
    }
}
