package com.example.vod.common.domain.media;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 切章 / 缩略图死信表。同一 task_id 重复停放时覆盖失败原因和次数。
 */
@Mapper
public interface TaskDeadLetterMapper {

    @Insert("INSERT INTO task_dead_letter " +
            "(task_id, media_id, file_id, object_key, pipeline, payload, attempt, error_msg) " +
            "VALUES (#{taskId}, #{mediaId}, #{fileId}, #{objectKey}, #{pipeline}, #{payload}, " +
            "#{attempt}, #{errorMsg}) " +
            "ON DUPLICATE KEY UPDATE " +
            "attempt = VALUES(attempt), error_msg = VALUES(error_msg), object_key = VALUES(object_key), " +
            "pipeline = VALUES(pipeline), payload = VALUES(payload)")
    int upsert(TaskDeadLetter row);

    @Select("SELECT id, task_id, media_id, file_id, object_key, pipeline, payload, attempt, error_msg, created_at " +
            "FROM task_dead_letter WHERE file_id = #{fileId} ORDER BY id DESC LIMIT 1")
    TaskDeadLetter findLatestByFileId(@Param("fileId") String fileId);

    @Delete("DELETE FROM task_dead_letter WHERE media_id = #{mediaId}")
    int deleteByMediaId(@Param("mediaId") Long mediaId);

    @Delete("DELETE FROM task_dead_letter WHERE task_id = #{taskId}")
    int deleteByTaskId(@Param("taskId") Long taskId);
}
