package com.example.vod.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 媒资生命周期：未 commit 上传、失败残留、卡住任务扫描。
 */
@ConfigurationProperties(prefix = "vod.lifecycle")
public record LifecycleProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("120") int uploadingTtlMinutes,
        @DefaultValue("7") int failedRetentionDays,
        @DefaultValue("30") int stuckMinutes,
        @DefaultValue("50") int batchSize
) {
    public int uploadingTtlMinutes() {
        return uploadingTtlMinutes <= 0 ? 120 : uploadingTtlMinutes;
    }

    public int failedRetentionDays() {
        return failedRetentionDays <= 0 ? 7 : failedRetentionDays;
    }

    public int stuckMinutes() {
        return stuckMinutes <= 0 ? 30 : stuckMinutes;
    }

    public int batchSize() {
        return batchSize <= 0 ? 50 : Math.min(batchSize, 200);
    }
}
