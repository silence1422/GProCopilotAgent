package com.silencelee.agent;

/**
 * 自动深度待机（power.sleep）的纯 Java 校验与去抖规格。
 *
 * 自动休眠路径采用 Fail-Closed：仅当当前信号源可解析且等于要求值时才允许放行；
 * 信号源缺失、非数字、越界或与要求值不一致一律跳过。
 * 投屏态仅当 sys_cast_state 明确为 "1"（全屏）或 "2"（画中画）时拦截，
 * null / 缺失 / 其他值按未投屏处理并放行。
 */
public final class PowerSleepSpec {
    /** current_source_for_tvplayer：当前真实活跃输入源（34 表示桌面/本地）。 */
    public static final String KEY_CURRENT_SOURCE = "current_source_for_tvplayer";
    /** sys_cast_state：0 空闲，1 全屏投屏，2 画中画投屏。 */
    public static final String KEY_CAST_STATE = "sys_cast_state";
    public static final String CAST_STATE_PLAYING = "1";
    public static final String CAST_STATE_PLAYING_PIP = "2";
    /** 重复放行的冷却去抖窗口。 */
    public static final long COOLDOWN_MS = 3_000L;
    /** ACK 返回后延迟调用 TvService 5600 的时间，确保会话先 flush 响应。 */
    public static final long SLEEP_DELAY_MS = 90L;

    public enum Decision {
        ALLOW,
        SKIP,
    }

    private PowerSleepSpec() {
    }

    /**
     * 自动休眠路径的源校验。
     *
     * @param currentSourceRaw Settings.System current_source_for_tvplayer 原始字符串
     * @param castStateRaw Settings.Global sys_cast_state 原始字符串
     * @param requireInputSource 调用方要求的目标输入源编号（USB-C = 30）
     */
    public static Decision decide(String currentSourceRaw, String castStateRaw,
                                  int requireInputSource) {
        Integer current = parseStrictInt(currentSourceRaw);
        if (current == null) return Decision.SKIP;
        if (current != requireInputSource) return Decision.SKIP;
        if (CAST_STATE_PLAYING.equals(castStateRaw)
                || CAST_STATE_PLAYING_PIP.equals(castStateRaw)) {
            return Decision.SKIP;
        }
        return Decision.ALLOW;
    }

    /** 严格解析整数；null、空串、带非数字字符或越界均返回 null。 */
    public static Integer parseStrictInt(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        try {
            return Integer.valueOf(trimmed);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 基于单调时钟的 3 秒冷却门。 */
    public static final class Cooldown {
        private final long windowMs;
        private long lastAllowedAt = Long.MIN_VALUE;

        public Cooldown() {
            this(COOLDOWN_MS);
        }

        public Cooldown(long windowMs) {
            this.windowMs = Math.max(0L, windowMs);
        }

        /** 允许时记录时间并返回 true；窗口内重复调用返回 false。 */
        public synchronized boolean tryAcquire(long nowMs) {
            if (lastAllowedAt != Long.MIN_VALUE && nowMs >= lastAllowedAt
                    && nowMs - lastAllowedAt < windowMs) {
                return false;
            }
            lastAllowedAt = nowMs;
            return true;
        }

        public synchronized void reset() {
            lastAllowedAt = Long.MIN_VALUE;
        }
    }
}
