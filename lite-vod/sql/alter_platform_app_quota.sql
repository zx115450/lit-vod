-- 已有库增量：调用方归属、multipart 会话、配额计量字段
-- 列已存在时报 Duplicate column，可忽略后继续。
USE lite_vod;

ALTER TABLE media
  ADD COLUMN app_id VARCHAR(64) NOT NULL DEFAULT 'default'
    COMMENT '调用方应用标识，如 bookstore / academy / debug' AFTER file_id,
  ADD COLUMN multipart_upload_id VARCHAR(128) NULL
    COMMENT '未完成的 MinIO multipart uploadId，供 TTL 清理 abort' AFTER preview_seconds;

CREATE INDEX idx_media_app_id ON media (app_id);
CREATE INDEX idx_media_status_created ON media (status, create_time);

-- 存量媒资默认归到书城调用方；学堂接入后各自写入自己的 app_id
UPDATE media SET app_id = 'bookstore' WHERE app_id = 'default' OR app_id IS NULL OR app_id = '';
