package com.example.vod.worker.consumer;

import com.example.vod.common.IdGenerator;
import com.example.vod.common.document.ChapterPiece;
import com.example.vod.common.document.ChapterSplitter;
import com.example.vod.common.domain.media.AssetType;
import com.example.vod.common.domain.media.Media;
import com.example.vod.common.domain.media.MediaMapper;
import com.example.vod.common.domain.media.MediaStatus;
import com.example.vod.common.domain.media.MediaTask;
import com.example.vod.common.domain.media.MediaTaskMapper;
import com.example.vod.common.domain.media.MediaTaskStatus;
import com.example.vod.common.domain.media.MediaTaskType;
import com.example.vod.common.domain.media.SplitRule;
import com.example.vod.common.messaging.DocumentSplitTaskMessage;
import com.example.vod.common.messaging.RabbitConfig;
import com.example.vod.common.messaging.TaskRetry;
import com.example.vod.common.storage.MinioStorage;
import com.example.vod.common.storage.ObjectKeys;
import com.example.vod.worker.callback.CallbackNotifier;
import com.example.vod.worker.callback.CallbackPayload;
import com.example.vod.worker.config.WorkerProperties;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * DOCUMENT 切章消费者：按 {@link SplitRule} 切章，每章一个 MinIO 对象 + 一条 CHAPTER media。
 *
 * <p>独立队列 {@code vod.document.split}，并发 1，不调用 FFmpeg。
 * 可重试失败走延迟等待队列；切不出章 / 非 UTF-8 视为毒消息，不重试直接进 DLQ。
 * 次数用尽 → 父 FAILED + 死信表 + 失败回调。
 */
@Slf4j
@Component
public class DocumentSplitConsumer {

    private static final int FILENAME_MAX = 255;

    private final MediaMapper mediaMapper;
    private final MediaTaskMapper mediaTaskMapper;
    private final MinioStorage minioStorage;
    private final WorkerProperties props;
    private final CallbackNotifier callbackNotifier;
    private final TaskRetrySupport retrySupport;

    public DocumentSplitConsumer(MediaMapper mediaMapper,
                                 MediaTaskMapper mediaTaskMapper,
                                 MinioStorage minioStorage,
                                 WorkerProperties props,
                                 CallbackNotifier callbackNotifier,
                                 TaskRetrySupport retrySupport) {
        this.mediaMapper = mediaMapper;
        this.mediaTaskMapper = mediaTaskMapper;
        this.minioStorage = minioStorage;
        this.props = props;
        this.callbackNotifier = callbackNotifier;
        this.retrySupport = retrySupport;
    }

    @RabbitListener(queues = RabbitConfig.DOCUMENT_SPLIT_QUEUE, concurrency = "1")
    public void onMessage(@Payload DocumentSplitTaskMessage message,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag,
                          Channel channel) throws IOException {
        String fileId = message.fileId();
        Long taskId = message.taskId();
        SplitRule rule = message.splitRuleOrDefault();
        log.info("received document split fileId={} taskId={} splitRule={}", fileId, taskId, rule);

        Path workDir = Path.of(props.tempDir(), "split-" + fileId);
        int attempt = 0;
        try {
            MediaTask task = mediaTaskMapper.findById(taskId);
            if (task == null) {
                log.warn("split task not found, ack and drop: taskId={}", taskId);
                TaskRetrySupport.ack(channel, deliveryTag);
                return;
            }

            attempt = (task.getAttempt() == null ? 0 : task.getAttempt()) + 1;
            mediaTaskMapper.updateRunning(taskId, MediaTaskStatus.RUNNING, attempt);

            Files.createDirectories(workDir);
            Path sourceFile = workDir.resolve("source.bin");
            minioStorage.download(message.objectKey(), sourceFile);
            String text = Files.readString(sourceFile, StandardCharsets.UTF_8);

            List<ChapterPiece> pieces = ChapterSplitter.split(text, rule);
            if (pieces.isEmpty()) {
                parkPoison(message, attempt, "no chapters found for splitRule=" + rule,
                        channel, deliveryTag);
                return;
            }

            // 重投递 / 重跑：先清旧 chap 与 CHAPTER 行再写
            cleanupPartial(fileId);

            Media parent = mediaMapper.findByFileId(fileId);
            String appId = parent != null && parent.getAppId() != null && !parent.getAppId().isBlank()
                    ? parent.getAppId()
                    : "default";
            for (ChapterPiece piece : pieces) {
                writeChapter(fileId, piece, workDir, appId);
            }

            mediaMapper.updateStatus(fileId, MediaStatus.FINISHED);
            mediaTaskMapper.updateFinished(taskId, MediaTaskStatus.SUCCESS, null);
            log.info("document split finished fileId={} taskId={} chapters={}",
                    fileId, taskId, pieces.size());
            callbackNotifier.notifyAsync(CallbackPayload.documentProcessed(fileId));
            TaskRetrySupport.ack(channel, deliveryTag);
        } catch (TaskRetrySupport.DeadLetterParkException e) {
            throw e;
        } catch (Exception ex) {
            handleFailure(message, attempt, ex, channel, deliveryTag);
        } finally {
            WorkDirCleaner.cleanup(workDir);
        }
    }

    private void handleFailure(DocumentSplitTaskMessage message, int attempt, Throwable cause,
                               Channel channel, long deliveryTag) throws IOException {
        settleFailure(message, attempt, TaskRetrySupport.summarize(cause), isPoison(cause),
                channel, deliveryTag, cause);
    }

    private void parkPoison(DocumentSplitTaskMessage message, int attempt, String errorMsg,
                            Channel channel, long deliveryTag) throws IOException {
        settleFailure(message, attempt, errorMsg, true, channel, deliveryTag, null);
    }

    private void settleFailure(DocumentSplitTaskMessage message, int attempt, String errorMsg,
                               boolean poison, Channel channel, long deliveryTag,
                               Throwable cause) throws IOException {
        String fileId = message.fileId();
        Long taskId = message.taskId();
        String truncated = TaskRetrySupport.truncate(errorMsg);
        if (cause != null) {
            log.error("document split failed fileId={} taskId={} attempt={}/{}: {}",
                    fileId, taskId, attempt, props.maxAttempts(), truncated, cause);
        } else {
            log.warn("document split empty fileId={} {}", fileId, truncated);
        }

        cleanupPartial(fileId);

        boolean retry = !poison && retrySupport.canRetry(attempt, props.maxAttempts());
        if (retry) {
            // 重试等待期间保持 PROCESSING，避免书城把中间态 FAILED 当成终态
            mediaMapper.updateFailed(fileId, MediaStatus.PROCESSING, truncated);
        } else {
            mediaMapper.updateFailed(fileId, MediaStatus.FAILED, truncated);
            if (taskId != null) {
                mediaTaskMapper.updateFinished(taskId, MediaTaskStatus.FAILED, truncated);
            }
        }

        String payload = "{\"splitRule\":\"" + message.splitRuleOrDefault().name() + "\"}";
        boolean retried = retrySupport.completeFailure(
                TaskRetry.Pipeline.DOCUMENT_SPLIT,
                message,
                taskId,
                attempt,
                props.maxAttempts(),
                truncated,
                poison,
                () -> retrySupport.persist(TaskRetrySupport.deadLetter(
                        taskId, message.mediaId(), fileId, message.objectKey(),
                        MediaTaskType.SPLIT_CHAPTER.name(), payload, attempt, truncated)),
                channel,
                deliveryTag);
        if (!retried) {
            callbackNotifier.notifyAsync(CallbackPayload.documentFailed(fileId, truncated));
        }
    }

    private static boolean isPoison(Throwable cause) {
        Throwable current = cause;
        while (current != null) {
            if (current instanceof CharacterCodingException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private void writeChapter(String sourceFileId, ChapterPiece piece, Path workDir, String appId) throws IOException {
        String chapterFileId = IdGenerator.fileId();
        String objectKey = ObjectKeys.chapter(sourceFileId, piece.chapterNo());
        Path local = workDir.resolve(String.format("%03d.md", piece.chapterNo()));
        Files.writeString(local, piece.content(), StandardCharsets.UTF_8);
        minioStorage.uploadFile(objectKey, local, "text/markdown; charset=utf-8");

        long byteSize = Files.size(local);
        Media chapter = new Media();
        chapter.setFileId(chapterFileId);
        chapter.setAppId(appId);
        chapter.setAssetType(AssetType.CHAPTER);
        chapter.setObjectKey(objectKey);
        chapter.setFilename(truncateFilename(piece.title()));
        chapter.setMimeType(AssetType.CHAPTER.defaultMimeType());
        chapter.setParentFileId(sourceFileId);
        chapter.setChapterNo(piece.chapterNo());
        // MVP：page_count 复用为 wordCount（CHAPTER 无页数语义）
        chapter.setPageCount(piece.wordCount());
        chapter.setSize(byteSize);
        chapter.setStatus(MediaStatus.FINISHED);
        mediaMapper.insert(chapter);
        log.info("chapter written source={} chapterNo={} fileId={} wordCount={}",
                sourceFileId, piece.chapterNo(), chapterFileId, piece.wordCount());
    }

    private void cleanupPartial(String sourceFileId) {
        try {
            minioStorage.removePrefix(ObjectKeys.chapterPrefix(sourceFileId));
        } catch (Exception e) {
            log.warn("cleanup chap prefix failed source={}: {}", sourceFileId, e.toString());
        }
        try {
            mediaMapper.deleteByParentFileId(sourceFileId);
        } catch (Exception e) {
            log.warn("cleanup CHAPTER rows failed source={}: {}", sourceFileId, e.toString());
        }
    }

    private static String truncateFilename(String title) {
        if (title == null || title.isBlank()) {
            return "chapter.md";
        }
        return title.length() <= FILENAME_MAX ? title : title.substring(0, FILENAME_MAX);
    }
}
