package com.example.vod.caller;

/**
 * 当前请求的调用方。公开 {@code /vod} 为 debug（不强制归属）；
 * {@code /internal/medias} 由 Token 解析出 appId 并强制归属。
 */
public final class CallerContext {

    public static final String APP_DEFAULT = "default";
    public static final String APP_DEBUG = "debug";
    public static final String APP_BOOKSTORE = "bookstore";
    public static final String APP_ACADEMY = "academy";

    private static final ThreadLocal<Caller> HOLDER = new ThreadLocal<>();

    private CallerContext() {
    }

    public record Caller(String appId, boolean enforceOwnership) {
        public Caller {
            if (appId == null || appId.isBlank()) {
                appId = APP_DEFAULT;
            }
        }
    }

    public static void set(Caller caller) {
        HOLDER.set(caller);
    }

    public static Caller current() {
        return HOLDER.get();
    }

    public static String currentAppId() {
        Caller caller = HOLDER.get();
        return caller == null ? APP_DEBUG : caller.appId();
    }

    public static boolean enforceOwnership() {
        Caller caller = HOLDER.get();
        return caller != null && caller.enforceOwnership();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
