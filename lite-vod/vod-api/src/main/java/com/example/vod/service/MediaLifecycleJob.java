package com.example.vod.service;

import com.example.vod.common.domain.media.Media;
import com.example.vod.common.domain.media.MediaMapper;
import com.example.vod.common.domain.media.MediaStatus;
import com.example.vod.common.domain.media.MediaTask;
import com.example.vod.common.domain.media.MediaTaskMapper;
import com.example.vod.common.storage.MinioStorage;
import com.example.vod.common.storage.ObjectKeys;
import com.example.vod.config.LifecycleProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 定时清理过期 UPLOADING、超期 FAILED，并扫描卡住的处理任务。
 */
@Component
public class MediaLifecycleJob {

    private static final Logger log = LoggerFactory.getLogger(MediaLifecycleJob.class);

    private final LifecycleProperties props;
    private final MediaMapper mediaMapper;
    private final MediaTaskMapper mediaTaskMapper;
    private final MinioStorage minioStorage;
    private final MediaService mediaService;
    private final VodMetrics metrics;

    public MediaLifecycleJob(LifecycleProperties props,
                             MediaMapper mediaMapper,
                             MediaTaskMapper mediaTaskMapper,
                             MinioStorage minioStorage,
                             MediaService mediaService,
                             VodMetrics metrics) {
        this.props = props;
        this.mediaMapper = mediaMapper;
        this.mediaTaskMapper = mediaTaskMapper;
        this.minioStorage = minioStorage;
        this.mediaService = mediaService;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${vod.lifecycle.scan-interval-ms:300000}")
    public void scan() {
        if (!props.enabled()) {
            return;
        }
        cleanUploading();
        cleanFailed();
        warnStuck();
    }

    void cleanUploading() {
        LocalDateTime before = LocalDateTime.now().minusMinutes(props.uploadingTtlMinutes());
        List<Media> stale = mediaMapper.findByStatusOlderThan(MediaStatus.UPLOADING, before, props.batchSize());
        for (Media media : stale) {
            try {
                abortMultipartQuietly(media);
                if (media.getFileId() != null) {
                    minioStorage.removePrefix(ObjectKeys.rawPrefix(media.getFileId()));
                }
                mediaMapper.deleteByFileId(media.getFileId());
                metrics.lifecycleCleaned();
                log.info("lifecycle cleaned uploading fileId={} appId={}", media.getFileId(), media.getAppId());
            } catch (Exception e) {
                log.warn("lifecycle clean uploading failed fileId={}: {}", media.getFileId(), e.toString());
            }
        }
    }

    void cleanFailed() {
        LocalDateTime before = LocalDateTime.now().minusDays(props.failedRetentionDays());
        List<Media> stale = mediaMapper.findByStatusOlderThan(MediaStatus.FAILED, before, props.batchSize());
        for (Media media : stale) {
            try {
                mediaService.delete(media.getFileId());
                metrics.lifecycleCleaned();
                log.info("lifecycle cleaned failed fileId={} appId={}", media.getFileId(), media.getAppId());
            } catch (Exception e) {
                log.warn("lifecycle clean failed fileId={}: {}", media.getFileId(), e.toString());
            }
        }
    }

    void warnStuck() {
        LocalDateTime before = LocalDateTime.now().minusMinutes(props.stuckMinutes());
        List<Media> processing = mediaMapper.findStuckProcessing(before, props.batchSize());
        for (Media media : processing) {
            log.warn("stuck PROCESSING fileId={} appId={} updated={}",
                    media.getFileId(), media.getAppId(), media.getUpdateTime());
        }
        List<MediaTask> tasks = mediaTaskMapper.findStuck(before, props.batchSize());
        for (MediaTask task : tasks) {
            log.warn("stuck task taskId={} fileId={} status={} created={}",
                    task.getId(), task.getFileId(), task.getStatus(), task.getCreatedAt());
        }
    }

    private void abortMultipartQuietly(Media media) {
        String uploadId = media.getMultipartUploadId();
        if (uploadId == null || uploadId.isBlank() || media.getObjectKey() == null) {
            return;
        }
        try {
            minioStorage.abortMultipartUpload(media.getObjectKey(), uploadId);
        } catch (Exception e) {
            log.warn("abort stale multipart fileId={}: {}", media.getFileId(), e.toString());
        }
    }
}
