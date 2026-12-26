package com.example.vod.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * vod-api 业务计数。无 Actuator 时 MeterRegistry 仍可由简单实现兜底；
 * 正式暴露走 {@code /actuator/prometheus}。
 */
@Component
public class VodMetrics {

    private final Counter uploadSignature;
    private final Counter commitOk;
    private final Counter commitRejected;
    private final Counter playSign;
    private final Counter objectSign;
    private final Counter playAuthForbidden;
    private final Counter quotaRejected;
    private final Counter rateLimited;
    private final Counter lifecycleCleaned;

    public VodMetrics(MeterRegistry registry) {
        this.uploadSignature = registry.counter("vod_upload_signature_total");
        this.commitOk = registry.counter("vod_commit_total", "result", "ok");
        this.commitRejected = registry.counter("vod_commit_total", "result", "rejected");
        this.playSign = registry.counter("vod_play_sign_total");
        this.objectSign = registry.counter("vod_object_sign_total");
        this.playAuthForbidden = registry.counter("vod_play_auth_forbidden_total");
        this.quotaRejected = registry.counter("vod_quota_rejected_total");
        this.rateLimited = registry.counter("vod_rate_limited_total");
        this.lifecycleCleaned = registry.counter("vod_lifecycle_cleaned_total");
    }

    public void uploadSignature() {
        uploadSignature.increment();
    }

    public void commitOk() {
        commitOk.increment();
    }

    public void commitRejected() {
        commitRejected.increment();
    }

    public void playSign() {
        playSign.increment();
    }

    public void objectSign() {
        objectSign.increment();
    }

    public void playAuthForbidden() {
        playAuthForbidden.increment();
    }

    public void quotaRejected() {
        quotaRejected.increment();
    }

    public void rateLimited() {
        rateLimited.increment();
    }

    public void lifecycleCleaned() {
        lifecycleCleaned.increment();
    }
}
