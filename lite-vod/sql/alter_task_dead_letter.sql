-- 已有库增量：切章 / 缩略图死信表（与 vod.document.split.dlq、vod.image.thumbnail.dlq 成对）
USE lite_vod;

CREATE TABLE IF NOT EXISTS task_dead_letter (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    task_id          BIGINT       NOT NULL COMMENT 'media_task.id，一任务一行',
    media_id         BIGINT       NOT NULL COMMENT 'media.id',
    file_id          VARCHAR(64)  NOT NULL COMMENT '媒资 fileId',
    object_key       VARCHAR(512) NOT NULL COMMENT '原始对象键，重放消息用',
    pipeline         VARCHAR(32)  NOT NULL COMMENT 'SPLIT_CHAPTER / THUMBNAIL',
    payload          VARCHAR(512)          DEFAULT NULL COMMENT '重放扩展 JSON',
    attempt          INT          NOT NULL COMMENT '停放时的尝试次数',
    error_msg        VARCHAR(512)          DEFAULT NULL COMMENT '失败原因',
    created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '落入死信的时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_task_dead_task_id (task_id),
    KEY idx_task_dead_file_id (file_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='切章/缩略图死信，与对应 DLQ 成对';
