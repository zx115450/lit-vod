package com.example.vod.service;

import com.example.vod.caller.CallerContext;
import com.example.vod.common.domain.media.MediaMapper;
import com.example.vod.config.InternalProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 按调用方做存储量、转码时长与签发 QPS 限制。
 *
 * <p>QPS 为进程内滑动秒窗，适合当前单实例部署；多实例需改 Redis。
 * 配额 0 表示不限制。debug 公开面不限额。
 */
@Service
public class QuotaService {

    private final InternalProperties internalProperties;
    private final MediaMapper mediaMapper;
    private final VodMetrics metrics;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public QuotaService(InternalProperties internalProperties, MediaMapper mediaMapper, VodMetrics metrics) {
        this.internalProperties = internalProperties;
        this.mediaMapper = mediaMapper;
        this.metrics = metrics;
    }

    public void checkStorage(long additionalBytes) {
        InternalProperties.AppClient client = currentClient();
        if (client == null || client.maxStorageBytes() <= 0) {
            return;
        }
        String appId = CallerContext.currentAppId();
        long used = mediaMapper.sumSizeByAppId(appId);
        long extra = Math.max(0, additionalBytes);
        if (used + extra > client.maxStorageBytes()) {
            metrics.quotaRejected();
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "storage quota exceeded for app " + appId);
        }
    }

    public void checkTranscode() {
        InternalProperties.AppClient client = currentClient();
        if (client == null || client.maxTranscodeSeconds() <= 0) {
            return;
        }
        String appId = CallerContext.currentAppId();
        double used = mediaMapper.sumVideoDurationByAppId(appId);
        if (used >= client.maxTranscodeSeconds()) {
            metrics.quotaRejected();
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "transcode quota exceeded for app " + appId);
        }
    }

    public void checkSignRate() {
        if (!CallerContext.enforceOwnership()) {
            return;
        }
        InternalProperties.AppClient client = currentClient();
        int qps = client == null ? 50 : client.signQps();
        String appId = CallerContext.currentAppId();
        if (!windows.computeIfAbsent(appId, k -> new Window()).tryAcquire(qps)) {
            metrics.rateLimited();
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "sign qps exceeded for app " + appId);
        }
    }

    private InternalProperties.AppClient currentClient() {
        if (!CallerContext.enforceOwnership()) {
            return null;
        }
        return internalProperties.apps().get(CallerContext.currentAppId());
    }

    private static final class Window {
        private volatile long epochSecond;
        private final AtomicInteger count = new AtomicInteger();

        synchronized boolean tryAcquire(int qps) {
            long now = System.currentTimeMillis() / 1000L;
            if (now != epochSecond) {
                epochSecond = now;
                count.set(0);
            }
            return count.incrementAndGet() <= qps;
        }
    }
}
