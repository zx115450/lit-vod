package com.example.vod.worker.consumer;

import com.example.vod.common.domain.media.MediaStatus;
import com.example.vod.common.domain.media.MediaMapper;
import com.example.vod.common.domain.media.MediaTask;
import com.example.vod.common.domain.media.MediaTaskMapper;
import com.example.vod.common.domain.media.MediaTaskStatus;
import com.example.vod.common.domain.media.MediaTaskType;
import com.example.vod.common.messaging.RabbitConfig;
import com.example.vod.common.messaging.TaskRetry;
import com.example.vod.common.messaging.ThumbnailTaskMessage;
import com.example.vod.common.storage.MinioStorage;
import com.example.vod.common.storage.ObjectKeys;
import com.example.vod.worker.config.WorkerProperties;
import com.example.vod.worker.image.ThumbnailEncoder;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * IMAGE 缩略图消费者：生成 {@code img/{fileId}/cover.jpg}。
 *
 * <p>独立队列 {@code vod.image.thumbnail}，并发 1，不调用 FFmpeg。
 * 下载 / 上传等瞬时失败走延迟重试；解码失败仍按 L5 保留原图并 FINISHED。
 * 瞬时失败次数用尽：保留原图 FINISHED，任务 FAILED 并进 DLQ，便于人工重放补封面。
 */
@Slf4j
@Component
public class ThumbnailConsumer {

    private final MediaMapper mediaMapper;
    private final MediaTaskMapper mediaTaskMapper;
    private final MinioStorage minioStorage;
    private final WorkerProperties props;
    private final TaskRetrySupport retrySupport;

    public ThumbnailConsumer(MediaMapper mediaMapper,
                             MediaTaskMapper mediaTaskMapper,
                             MinioStorage minioStorage,
                             WorkerProperties props,
                             TaskRetrySupport retrySupport) {
        this.mediaMapper = mediaMapper;
        this.mediaTaskMapper = mediaTaskMapper;
        this.minioStorage = minioStorage;
        this.props = props;
        this.retrySupport = retrySupport;
    }

    @RabbitListener(queues = RabbitConfig.IMAGE_THUMBNAIL_QUEUE, concurrency = "1")
    public void onMessage(@Payload ThumbnailTaskMessage message,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag,
                          Channel channel) throws IOException {
        String fileId = message.fileId();
        Long taskId = message.taskId();
        log.info("received thumbnail fileId={} taskId={}", fileId, taskId);

        Path workDir = Path.of(props.tempDir(), "thumb-" + fileId);
        int attempt = 0;
        try {
            MediaTask task = mediaTaskMapper.findById(taskId);
            if (task == null) {
                log.warn("thumbnail task not found, ack and drop: taskId={}", taskId);
                TaskRetrySupport.ack(channel, deliveryTag);
                return;
            }

            attempt = (task.getAttempt() == null ? 0 : task.getAttempt()) + 1;
            mediaTaskMapper.updateRunning(taskId, MediaTaskStatus.RUNNING, attempt);

            Files.createDirectories(workDir);
            Path sourceFile = workDir.resolve("source.bin");
            Path coverFile = workDir.resolve("cover.jpg");
            minioStorage.download(message.objectKey(), sourceFile);
            try {
                ThumbnailEncoder.writeCoverJpeg(sourceFile, coverFile);
            } catch (IOException decodeEx) {
                // 坏图重试无意义：保留原图，任务记 SUCCESS（L5）
                keepOriginal(fileId, taskId, message.objectKey(), decodeEx.getMessage());
                TaskRetrySupport.ack(channel, deliveryTag);
                return;
            }
            String coverKey = ObjectKeys.imageCover(fileId);
            minioStorage.uploadFile(coverKey, coverFile, "image/jpeg");
            mediaMapper.updateThumbnailResult(fileId, MediaStatus.FINISHED, coverKey, coverKey, null);
            mediaTaskMapper.updateFinished(taskId, MediaTaskStatus.SUCCESS, null);
            log.info("thumbnail finished fileId={} taskId={} cover={}", fileId, taskId, coverKey);
            TaskRetrySupport.ack(channel, deliveryTag);
        } catch (TaskRetrySupport.DeadLetterParkException e) {
            throw e;
        } catch (Exception ex) {
            handleTransientFailure(message, attempt, ex, channel, deliveryTag);
        } finally {
            WorkDirCleaner.cleanup(workDir);
        }
    }

    private void handleTransientFailure(ThumbnailTaskMessage message, int attempt, Throwable cause,
                                        Channel channel, long deliveryTag) throws IOException {
        String fileId = message.fileId();
        Long taskId = message.taskId();
        String errorMsg = TaskRetrySupport.summarize(cause);
        log.error("thumbnail worker failed fileId={} taskId={} attempt={}/{}: {}",
                fileId, taskId, attempt, props.maxAttempts(), errorMsg, cause);

        boolean retry = retrySupport.canRetry(attempt, props.maxAttempts());
        String note = TaskRetrySupport.truncate("thumbnail skipped: " + errorMsg);
        if (retry) {
            mediaMapper.updateFailed(fileId, MediaStatus.PROCESSING, errorMsg);
        } else {
            // 次数用尽：L5 仍保证原图可访问，同时停放 DLQ 供重放
            mediaMapper.updateThumbnailResult(fileId, MediaStatus.FINISHED, message.objectKey(), null, note);
            if (taskId != null) {
                mediaTaskMapper.updateFinished(taskId, MediaTaskStatus.FAILED, note);
            }
        }
        retrySupport.completeFailure(
                TaskRetry.Pipeline.IMAGE_THUMBNAIL,
                message,
                taskId,
                attempt,
                props.maxAttempts(),
                retry ? errorMsg : note,
                false,
                () -> retrySupport.persist(TaskRetrySupport.deadLetter(
                        taskId, message.mediaId(), fileId, message.objectKey(),
                        MediaTaskType.THUMBNAIL.name(), null, attempt, note)),
                channel,
                deliveryTag);
    }

    private void keepOriginal(String fileId, Long taskId, String objectKey, String reason) {
        String note = TaskRetrySupport.truncate("thumbnail skipped: " + reason);
        log.warn("thumbnail skipped, keep original fileId={} taskId={}: {}", fileId, taskId, note);
        mediaMapper.updateThumbnailResult(fileId, MediaStatus.FINISHED, objectKey, null, note);
        mediaTaskMapper.updateFinished(taskId, MediaTaskStatus.SUCCESS, note);
    }
}
