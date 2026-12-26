package com.example.vod.service;

import com.example.vod.caller.CallerContext;
import com.example.vod.config.InternalProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * 校验 {@code X-Internal-Token}，并把调用方写入 {@link CallerContext}。
 *
 * <p>{@code appId} 以 YAML {@code vod.internal.apps} 的键为准。
 * SDK 应同时带 {@code X-App-Id}：此时 Token 必须匹配该 app 在 YAML 中的密钥。
 * 未带 {@code X-App-Id} 时，仍按 Token 反查 app（兼容旧调用方）；
 * 未命中任何 app 时回退全局 {@code vod.internal.token}，appId 为 {@code default}。
 */
@Component
public class InternalTokenValidator {

    public static final String HEADER = "X-Internal-Token";
    public static final String APP_HEADER = "X-App-Id";

    private final InternalProperties props;

    public InternalTokenValidator(InternalProperties props) {
        this.props = props;
    }

    public void requireValid(String provided) {
        requireValid(provided, null);
    }

    public void requireValid(String provided, String requestedAppId) {
        if (!props.enabled()) {
            CallerContext.set(new CallerContext.Caller(CallerContext.APP_DEBUG, false));
            return;
        }
        if (provided == null || provided.isBlank()) {
            throw unauthorized();
        }
        CallerContext.Caller matched = (requestedAppId == null || requestedAppId.isBlank())
                ? match(provided)
                : matchApp(requestedAppId.trim(), provided);
        if (matched == null) {
            throw unauthorized();
        }
        CallerContext.set(matched);
    }

    public InternalProperties.AppClient clientOf(String appId) {
        if (appId == null) {
            return null;
        }
        return props.apps().get(appId);
    }

    private CallerContext.Caller matchApp(String appId, String provided) {
        if (CallerContext.APP_DEFAULT.equals(appId)) {
            String legacy = props.token();
            if (!legacy.isBlank() && constantTimeEquals(legacy, provided)) {
                return new CallerContext.Caller(CallerContext.APP_DEFAULT, true);
            }
            throwIfUnconfigured();
            return null;
        }
        InternalProperties.AppClient client = props.apps().get(appId);
        if (client == null) {
            throwIfUnconfigured();
            return null;
        }
        String expected = client.token();
        if (!expected.isBlank() && constantTimeEquals(expected, provided)) {
            return new CallerContext.Caller(appId, true);
        }
        throwIfUnconfigured();
        return null;
    }

    private CallerContext.Caller match(String provided) {
        for (Map.Entry<String, InternalProperties.AppClient> e : props.apps().entrySet()) {
            InternalProperties.AppClient client = e.getValue();
            if (client == null) {
                continue;
            }
            String expected = client.token();
            if (!expected.isBlank() && constantTimeEquals(expected, provided)) {
                return new CallerContext.Caller(e.getKey(), true);
            }
        }
        String legacy = props.token();
        if (!legacy.isBlank() && constantTimeEquals(legacy, provided)) {
            return new CallerContext.Caller(CallerContext.APP_DEFAULT, true);
        }
        throwIfUnconfigured();
        return null;
    }

    private void throwIfUnconfigured() {
        String legacy = props.token();
        if (legacy.isBlank() && props.apps().values().stream().allMatch(c -> c == null || c.token().isBlank())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "internal token not configured");
        }
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                "invalid or missing " + HEADER + " / " + APP_HEADER);
    }

    static boolean constantTimeEquals(String a, String b) {
        byte[] left = a.getBytes(StandardCharsets.UTF_8);
        byte[] right = b.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(left, right);
    }
}
