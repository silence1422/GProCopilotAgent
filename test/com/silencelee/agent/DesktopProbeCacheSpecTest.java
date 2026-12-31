package com.silencelee.agent;

/** DesktopProbeCacheSpec：freshDesktop 绕过 2 秒正/负缓存。 */
public final class DesktopProbeCacheSpecTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        // 仅 desktop=true 且 freshDesktop=true 才强制刷新
        check(DesktopProbeCacheSpec.shouldForceRefresh(true, true), "desktop+fresh 强制刷新");
        check(!DesktopProbeCacheSpec.shouldForceRefresh(true, false), "默认/缺省 freshDesktop 不强制刷新");
        check(!DesktopProbeCacheSpec.shouldForceRefresh(false, true), "未请求桌面态时 freshDesktop 无效");
        check(!DesktopProbeCacheSpec.shouldForceRefresh(false, false), "两者皆 false 不刷新");

        // 2 秒缓存命中与过期
        check(DesktopProbeCacheSpec.CACHE_TTL_MS == 2_000L, "缓存 TTL 为 2000ms");
        check(DesktopProbeCacheSpec.shouldUseCache(1_000L, true, 1_500L, false),
                "2 秒内且有成功探测命中缓存");
        check(DesktopProbeCacheSpec.shouldUseCache(1_000L, true, 1_500L, false),
                "负缓存同样按 hasProbe 命中");
        check(!DesktopProbeCacheSpec.shouldUseCache(1_000L, true, 3_000L, false),
                "满 2 秒后缓存过期");
        check(!DesktopProbeCacheSpec.shouldUseCache(1_000L, false, 1_500L, false),
                "无探测结果不命中缓存");
        check(!DesktopProbeCacheSpec.shouldUseCache(1_000L, true, 1_500L, true),
                "freshDesktop=true 绕过 2 秒正缓存");
        check(!DesktopProbeCacheSpec.shouldUseCache(1_000L, true, 1_001L, true),
                "freshDesktop=true 即使刚写入也绕过缓存");
        check(!DesktopProbeCacheSpec.shouldUseCache(1_000L, false, 1_001L, true),
                "freshDesktop=true 也跳过缺失缓存状态直接探测");

        System.out.println("DesktopProbeCacheSpecTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void check(boolean condition, String name) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }
}
