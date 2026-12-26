package com.example.vod.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 服务间内部调用配置（业务 BFF ↔ vod-api）。
 *
 * <p>{@code apps} 的 YAML 键即调用方 {@code appId}。SDK 带 {@code X-App-Id} 时，
 * Token 必须匹配该键下的 {@code token}；未带 {@code X-App-Id} 时仍可按 Token 反查，
 * 或回退全局 {@code token}。
 * {@code enabled=false} 时跳过校验（仅本地调试）。
 * 配额字段为 0 表示不限制。
 */
@ConfigurationProperties(prefix = "vod.internal")
public class InternalProperties {

    private String token = "dev-internal-token-change-me";
    private boolean enabled = true;
    private Map<String, AppClient> apps = new LinkedHashMap<>();

    public InternalProperties() {
    }

    /** 单测兼容：仅全局 Token。 */
    public InternalProperties(String token, boolean enabled) {
        this.token = token;
        this.enabled = enabled;
    }

    public String token() {
        return token == null ? "" : token;
    }

    public boolean enabled() {
        return enabled;
    }

    public Map<String, AppClient> apps() {
        return apps == null ? Map.of() : apps;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Map<String, AppClient> getApps() {
        return apps;
    }

    public void setApps(Map<String, AppClient> apps) {
        this.apps = apps == null ? new LinkedHashMap<>() : apps;
    }

    public static class AppClient {
        private String token = "";
        private long maxStorageBytes = 0;
        private long maxTranscodeSeconds = 0;
        private int signQps = 50;

        public String token() {
            return token == null ? "" : token;
        }

        public long maxStorageBytes() {
            return Math.max(0, maxStorageBytes);
        }

        public long maxTranscodeSeconds() {
            return Math.max(0, maxTranscodeSeconds);
        }

        public int signQps() {
            return signQps <= 0 ? 50 : signQps;
        }

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }

        public long getMaxStorageBytes() {
            return maxStorageBytes;
        }

        public void setMaxStorageBytes(long maxStorageBytes) {
            this.maxStorageBytes = maxStorageBytes;
        }

        public long getMaxTranscodeSeconds() {
            return maxTranscodeSeconds;
        }

        public void setMaxTranscodeSeconds(long maxTranscodeSeconds) {
            this.maxTranscodeSeconds = maxTranscodeSeconds;
        }

        public int getSignQps() {
            return signQps;
        }

        public void setSignQps(int signQps) {
            this.signQps = signQps;
        }
    }
}
