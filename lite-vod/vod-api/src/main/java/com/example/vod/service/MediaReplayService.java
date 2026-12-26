package com.example.vod.service;

import com.example.vod.common.domain.media.AssetType;
import com.example.vod.common.domain.media.Media;
import com.example.vod.common.domain.media.MediaMapper;
import com.example.vod.common.domain.media.MediaStatus;
import com.example.vod.common.domain.media.MediaTask;
import com.example.vod.common.domain.media.MediaTaskMapper;
import com.example.vod.common.domain.media.MediaTaskStatus;
import com.example.vod.common.domain.media.MediaTaskType;
import com.example.vod.common.domain.media.ProcedureDeadLetter;
import com.example.vod.common.domain.media.ProcedureDeadLetterMapper;
import com.example.vod.common.domain.media.SplitRule;
import com.example.vod.common.domain.media.TaskDeadLetter;
import com.example.vod.common.domain.media.TaskDeadLetterMapper;
import com.example.vod.common.messaging.DocumentSplitTaskMessage;
import com.example.vod.common.messaging.ProcedureTaskMessage;
import com.example.vod.common.messaging.RabbitConfig;
import com.example.vod.common.messaging.ThumbnailTaskMessage;
import com.example.vod.controller.dto.MediaDto;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 死信人工重放：按 fileId 把最近一次失败任务重新投回对应业务队列。
 *
 * <p>不消费 DLQ 队列本身（避免和停放语义打架），以任务表 + 死信表为真相源重建消息。
 */
@Service
public class MediaReplayService {

    private final MediaMapper mediaMapper;
    private final MediaTaskMapper mediaTaskMapper;
    private final ProcedureDeadLetterMapper procedureDeadLetterMapper;
    private final TaskDeadLetterMapper taskDeadLetterMapper;
    private final RabbitTemplate rabbitTemplate;
    private final MediaService mediaService;

    public MediaReplayService(MediaMapper mediaMapper,
                              MediaTaskMapper mediaTaskMapper,
                              ProcedureDeadLetterMapper procedureDeadLetterMapper,
                              TaskDeadLetterMapper taskDeadLetterMapper,
                              RabbitTemplate rabbitTemplate,
                              MediaService mediaService) {
        this.mediaMapper = mediaMapper;
        this.mediaTaskMapper = mediaTaskMapper;
        this.procedureDeadLetterMapper = procedureDeadLetterMapper;
        this.taskDeadLetterMapper = taskDeadLetterMapper;
        this.rabbitTemplate = rabbitTemplate;
        this.mediaService = mediaService;
    }

    @Transactional
    public MediaDto replay(String fileId) {
        Media media = mediaService.requireVisible(fileId);
        if (media.getStatus() == MediaStatus.PROCESSING || media.getStatus() == MediaStatus.UPLOADING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "media is processing, cannot replay: " + fileId);
        }
        if (!mediaTaskMapper.findPendingByMediaId(media.getId()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "media has running task, cannot replay: " + fileId);
        }

        MediaTask task = mediaTaskMapper.findLatestByFileId(fileId);
        if (task == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "no task to replay: " + fileId);
        }

        AssetType assetType = media.getAssetType() != null ? media.getAssetType() : AssetType.VIDEO;
        TaskDeadLetter taskDead = taskDeadLetterMapper.findLatestByFileId(fileId);
        ProcedureDeadLetter procedureDead = procedureDeadLetterMapper.findLatestByFileId(fileId);

        boolean failedTask = task.getStatus() == MediaTaskStatus.FAILED;
        boolean thumbnailFallback = assetType == AssetType.IMAGE
                && taskDead != null
                && media.getStatus() == MediaStatus.FINISHED;
        if (!failedTask && procedureDead == null && taskDead == null && !thumbnailFallback) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "media is not in a replayable failed state: " + fileId);
        }
        if (media.getStatus() == MediaStatus.FINISHED && assetType != AssetType.IMAGE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "media already finished, cannot replay: " + fileId);
        }

        mediaTaskMapper.resetForReplay(task.getId());
        if (assetType == AssetType.IMAGE) {
            String originalKey = taskDead != null && taskDead.getObjectKey() != null
                    ? taskDead.getObjectKey()
                    : media.getObjectKey();
            mediaMapper.updateThumbnailResult(fileId, MediaStatus.PROCESSING, originalKey, null, null);
        } else {
            mediaMapper.updateStatus(fileId, MediaStatus.PROCESSING);
        }

        dispatch(media, task, procedureDead, taskDead);

        if (taskDead != null) {
            taskDeadLetterMapper.deleteByTaskId(task.getId());
        }
        if (procedureDead != null) {
            procedureDeadLetterMapper.deleteByTaskId(task.getId());
        }
        return mediaService.detail(fileId);
    }

    private void dispatch(Media media, MediaTask task,
                          ProcedureDeadLetter procedureDead, TaskDeadLetter taskDead) {
        String objectKey = media.getObjectKey();
        if (taskDead != null && taskDead.getObjectKey() != null) {
            objectKey = taskDead.getObjectKey();
        } else if (procedureDead != null && procedureDead.getObjectKey() != null) {
            objectKey = procedureDead.getObjectKey();
        }

        MediaTaskType type = task.getType() != null ? task.getType() : MediaTaskType.PROCEDURE;
        switch (type) {
            case SPLIT_CHAPTER -> rabbitTemplate.convertAndSend(
                    RabbitConfig.EXCHANGE_NAME,
                    RabbitConfig.DOCUMENT_SPLIT_ROUTING_KEY,
                    new DocumentSplitTaskMessage(
                            media.getFileId(), media.getId(), objectKey, task.getId(),
                            parseSplitRule(task.getPayload(), taskDead)));
            case THUMBNAIL -> rabbitTemplate.convertAndSend(
                    RabbitConfig.EXCHANGE_NAME,
                    RabbitConfig.IMAGE_THUMBNAIL_ROUTING_KEY,
                    new ThumbnailTaskMessage(media.getFileId(), media.getId(), objectKey, task.getId()));
            default -> rabbitTemplate.convertAndSend(
                    RabbitConfig.EXCHANGE_NAME,
                    RabbitConfig.ROUTING_KEY,
                    procedureMessage(media, task, objectKey, procedureDead));
        }
    }

    private static ProcedureTaskMessage procedureMessage(Media media, MediaTask task, String objectKey,
                                                         ProcedureDeadLetter dead) {
        ProcedureTaskMessage.TaskType taskType = ProcedureTaskMessage.TaskType.FULL;
        boolean progressive = false;
        Integer previewSeconds = media.getPreviewSeconds();
        if (dead != null) {
            if (dead.getTaskType() != null && !dead.getTaskType().isBlank()) {
                try {
                    taskType = ProcedureTaskMessage.TaskType.valueOf(dead.getTaskType());
                } catch (IllegalArgumentException ignore) {
                    taskType = ProcedureTaskMessage.TaskType.FULL;
                }
            }
            progressive = dead.getProgressive() != null && dead.getProgressive() == 1;
            if (dead.getPreviewSeconds() != null) {
                previewSeconds = dead.getPreviewSeconds();
            }
        }
        return new ProcedureTaskMessage(
                media.getFileId(), media.getId(), objectKey, task.getId(),
                taskType, progressive, previewSeconds);
    }

    private static SplitRule parseSplitRule(String payload, TaskDeadLetter dead) {
        String raw = payload;
        if ((raw == null || raw.isBlank()) && dead != null) {
            raw = dead.getPayload();
        }
        if (raw != null && raw.contains("TXT_CHAPTER")) {
            return SplitRule.TXT_CHAPTER;
        }
        return SplitRule.MARKDOWN;
    }
}
