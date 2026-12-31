package com.silencelee.agent;

/**
 * 桌面态探测缓存的纯 Java 判定规格。
 *
 * 常规 state {desktop:true} 命中 2 秒正/负缓存；切源回读传 freshDesktop=true 时
 * 跳过缓存直接探测（forceRefresh），探测结果仍按原代际 CAS 回写缓存。
 */
public final class DesktopProbeCacheSpec {
    /** 正/负缓存有效期。 */
    public static final long CACHE_TTL_MS = 2_000L;

    private DesktopProbeCacheSpec() {
    }

    /** 仅当同时请求桌面态且显式 freshDesktop=true 时强制刷新。 */
    public static boolean shouldForceRefresh(boolean desktopRequested, boolean freshDesktop) {
        return desktopRequested && freshDesktop;
    }

    /** 是否可直接复用缓存中的桌面态探测结果。 */
    public static boolean shouldUseCache(long checkedAtMs,
                                         boolean hasProbe,
                                         long nowMs,
                                         boolean forceRefresh) {
        return !forceRefresh && hasProbe && nowMs - checkedAtMs < CACHE_TTL_MS;
    }
}
