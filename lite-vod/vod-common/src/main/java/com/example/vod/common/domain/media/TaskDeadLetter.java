package com.example.vod.common.domain.media;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 切章 / 缩略图死信行，对应 {@code task_dead_letter}。
 * 与 {@code vod.document.split.dlq}、{@code vod.image.thumbnail.dlq} 成对：表可查询，队列留原始消息。
 */
@Data
@NoArgsConstructor
public class TaskDeadLetter {

    private Long id;
    private Long taskId;
    private Long mediaId;
    private String fileId;
    private String objectKey;
    /** {@link MediaTaskType#SPLIT_CHAPTER} / {@link MediaTaskType#THUMBNAIL} 等。 */
    private String pipeline;
    /** 重放用扩展 JSON，如 {@code {"splitRule":"MARKDOWN"}}。 */
    private String payload;
    private Integer attempt;
    private String errorMsg;
    private LocalDateTime createdAt;
}
