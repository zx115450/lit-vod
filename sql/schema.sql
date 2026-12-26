-- lite-vod Phase 0：media / media_task
-- 对齐《轻量版云点播》实现文档 5.1、5.2
-- 库名由 Compose MYSQL_DATABASE 创建（建议 lite_vod），此处不建库

USE lite_vod;

CREATE TABLE IF NOT EXISTS media (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    file_id      VARCHAR(64)  NOT NULL COMMENT '对外唯一标识，对齐腾讯 fileId',
    object_key   VARCHAR(512) NOT NULL COMMENT '原始对象键，如 raw/{fileId}/source.mp4',
    filename     VARCHAR(255)          DEFAULT NULL COMMENT '原始文件名',
    media_url    VARCHAR(512)          DEFAULT NULL COMMENT '播放入口，如 hls/{fileId}/index.m3u8',
    cover_url    VARCHAR(512)          DEFAULT NULL COMMENT '封面对象路径',
    duration     FLOAT                 DEFAULT NULL COMMENT '时长（秒）',
    size         BIGINT                DEFAULT NULL COMMENT '大小（字节）',
    status       TINYINT      NOT NULL DEFAULT 0 COMMENT '0上传中 1已上传 2处理中 3完成 4失败',
    error_msg    VARCHAR(512)          DEFAULT NULL COMMENT '失败原因',
    create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_media_file_id (file_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='媒资';

CREATE TABLE IF NOT EXISTS media_task (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    media_id     BIGINT       NOT NULL COMMENT '关联 media.id',
    file_id      VARCHAR(64)  NOT NULL COMMENT '冗余 fileId，便于日志',
    type         VARCHAR(32)  NOT NULL DEFAULT 'PROCEDURE' COMMENT 'TRANSCODE / COVER / PROCEDURE',
    status       TINYINT      NOT NULL DEFAULT 0 COMMENT '0 PENDING 1 RUNNING 2 SUCCESS 3 FAILED',
    attempt      INT          NOT NULL DEFAULT 0 COMMENT '重试次数',
    error_msg    VARCHAR(512)          DEFAULT NULL COMMENT '失败原因',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    finished_at  DATETIME              DEFAULT NULL COMMENT '结束时间',
    PRIMARY KEY (id),
    KEY idx_media_task_media_id (media_id),
    KEY idx_media_task_file_id (file_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='媒资处理任务';

CREATE TABLE IF NOT EXISTS procedure_dead_letter (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    task_id          BIGINT       NOT NULL COMMENT 'media_task.id，一任务一行',
    media_id         BIGINT       NOT NULL COMMENT 'media.id',
    file_id          VARCHAR(64)  NOT NULL COMMENT '媒资 fileId',
    object_key       VARCHAR(512) NOT NULL COMMENT '原始对象键，重放消息用',
    task_type        VARCHAR(16)  NOT NULL COMMENT 'FULL / FAST / LADDER',
    progressive      TINYINT      NOT NULL DEFAULT 0 COMMENT '1 表示渐进式',
    preview_seconds  INT                   DEFAULT NULL COMMENT '试看秒数',
    attempt          INT          NOT NULL COMMENT '停放时的尝试次数',
    error_msg        VARCHAR(512)          DEFAULT NULL COMMENT '失败原因',
    created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '落入死信的时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_dead_task_id (task_id),
    KEY idx_dead_file_id (file_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='转码死信，与队列 vod.procedure.dlq 成对';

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
