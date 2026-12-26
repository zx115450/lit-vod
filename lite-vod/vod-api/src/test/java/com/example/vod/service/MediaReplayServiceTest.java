package com.example.vod.service;

import com.example.vod.common.domain.media.AssetType;
import com.example.vod.common.domain.media.Media;
import com.example.vod.common.domain.media.MediaMapper;
import com.example.vod.common.domain.media.MediaStatus;
import com.example.vod.common.domain.media.MediaTask;
import com.example.vod.common.domain.media.MediaTaskMapper;
import com.example.vod.common.domain.media.MediaTaskStatus;
import com.example.vod.common.domain.media.MediaTaskType;
import com.example.vod.common.domain.media.ProcedureDeadLetterMapper;
import com.example.vod.common.domain.media.TaskDeadLetter;
import com.example.vod.common.domain.media.TaskDeadLetterMapper;
import com.example.vod.common.messaging.DocumentSplitTaskMessage;
import com.example.vod.common.messaging.RabbitConfig;
import com.example.vod.controller.dto.MediaDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MediaReplayServiceTest {

    private MediaMapper mediaMapper;
    private MediaTaskMapper mediaTaskMapper;
    private ProcedureDeadLetterMapper procedureDeadLetterMapper;
    private TaskDeadLetterMapper taskDeadLetterMapper;
    private RabbitTemplate rabbitTemplate;
    private MediaService mediaService;
    private MediaReplayService replayService;

    @BeforeEach
    void setUp() {
        mediaMapper = mock(MediaMapper.class);
        mediaTaskMapper = mock(MediaTaskMapper.class);
        procedureDeadLetterMapper = mock(ProcedureDeadLetterMapper.class);
        taskDeadLetterMapper = mock(TaskDeadLetterMapper.class);
        rabbitTemplate = mock(RabbitTemplate.class);
        mediaService = mock(MediaService.class);
        replayService = new MediaReplayService(
                mediaMapper, mediaTaskMapper, procedureDeadLetterMapper,
                taskDeadLetterMapper, rabbitTemplate, mediaService);
    }

    @Test
    void replayDocumentShouldResetAndRepublishSplit() {
        String fileId = "doc-fail";
        Media media = document(fileId, MediaStatus.FAILED);
        MediaTask task = failedTask(21L, fileId, MediaTaskType.SPLIT_CHAPTER, "{\"splitRule\":\"MARKDOWN\"}");
        TaskDeadLetter dead = new TaskDeadLetter();
        dead.setTaskId(21L);
        dead.setObjectKey(media.getObjectKey());
        dead.setPayload("{\"splitRule\":\"MARKDOWN\"}");

        when(mediaService.requireVisible(fileId)).thenReturn(media);
        when(mediaTaskMapper.findPendingByMediaId(media.getId())).thenReturn(List.of());
        when(mediaTaskMapper.findLatestByFileId(fileId)).thenReturn(task);
        when(taskDeadLetterMapper.findLatestByFileId(fileId)).thenReturn(dead);
        when(procedureDeadLetterMapper.findLatestByFileId(fileId)).thenReturn(null);
        MediaDto dto = mock(MediaDto.class);
        when(mediaService.detail(fileId)).thenReturn(dto);

        MediaDto result = replayService.replay(fileId);

        assertEquals(dto, result);
        verify(mediaTaskMapper).resetForReplay(21L);
        verify(mediaMapper).updateStatus(fileId, MediaStatus.PROCESSING);
        verify(rabbitTemplate).convertAndSend(
                eq(RabbitConfig.EXCHANGE_NAME),
                eq(RabbitConfig.DOCUMENT_SPLIT_ROUTING_KEY),
                any(DocumentSplitTaskMessage.class));
        verify(taskDeadLetterMapper).deleteByTaskId(21L);
    }

    @Test
    void replayShouldRejectWhenProcessing() {
        String fileId = "doc-busy";
        when(mediaService.requireVisible(fileId)).thenReturn(document(fileId, MediaStatus.PROCESSING));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> replayService.replay(fileId));
        assertEquals(409, ex.getStatusCode().value());
        verify(rabbitTemplate, never()).convertAndSend(anyString(), anyString(), any(Object.class));
    }

    private static Media document(String fileId, MediaStatus status) {
        Media media = new Media();
        media.setId(8L);
        media.setFileId(fileId);
        media.setAssetType(AssetType.DOCUMENT);
        media.setObjectKey("raw/" + fileId + "/source.bin");
        media.setStatus(status);
        return media;
    }

    private static MediaTask failedTask(Long id, String fileId, MediaTaskType type, String payload) {
        MediaTask task = new MediaTask();
        task.setId(id);
        task.setMediaId(8L);
        task.setFileId(fileId);
        task.setType(type);
        task.setStatus(MediaTaskStatus.FAILED);
        task.setPayload(payload);
        task.setAttempt(3);
        return task;
    }
}
