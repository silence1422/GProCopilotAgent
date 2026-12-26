package com.silencelee.agent;

import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/**
 * 取消静音后等待系统音频栈恢复真实状态。
 *
 * 静音前音量非零时必须等到「未静音且 volume > 0」；
 * 静音前音量本就是 0 时只需等到「未静音」，避免空等非零音量跑满上限。
 * 步长 15ms，总等待上限 250ms。
 */
final class UnmuteRestore {
    static final long STEP_MS = 15;
    static final long TIMEOUT_MS = 250;

    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** 显式 volume.set 后的状态迁移：目标为 0 清空记忆，否则记录非零音量。 */
    static int afterExplicitVolumeSet(int requestedVolume, int actualVolume) {
        if (requestedVolume <= 0) return -1;
        return actualVolume > 0 ? actualVolume : requestedVolume;
    }

    /** 即将进入静音前：仅在当前未静音时更新记忆。 */
    static int beforeMute(boolean currentlyMuted, int currentVolume, int lastNonZeroVolume) {
        if (currentlyMuted) return lastNonZeroVolume;
        return currentVolume > 0 ? currentVolume : -1;
    }

    /** 轮询读到实时状态：非静音且音量为 0 时清空记忆。 */
    static int onPolledVolume(int volume, boolean muted, int lastNonZeroVolume) {
        if (volume > 0) return volume;
        if (!muted && volume == 0) return -1;
        return lastNonZeroVolume;
    }

    /** state 响应与 state 事件对外输出策略：仅有效非零记忆才输出，否则返回 -1。 */
    static int reportedLastNonZero(int lastNonZeroVolume) {
        return lastNonZeroVolume > 0 ? lastNonZeroVolume : -1;
    }

    static int awaitRestored(IntSupplier volumeReader,
                             BooleanSupplier mutedReader,
                             boolean expectNonZero,
                             Sleeper sleeper) throws InterruptedException {
        long elapsed = 0;
        while (true) {
            int volume = volumeReader.getAsInt();
            boolean muted = mutedReader.getAsBoolean();
            if (!muted && (!expectNonZero || volume > 0)) return volume;
            // 下一次 15ms 轮询会超过总上限时不再等待，保证总耗时不超过 TIMEOUT_MS。
            if (elapsed + STEP_MS > TIMEOUT_MS) return volume;
            sleeper.sleep(STEP_MS);
            elapsed += STEP_MS;
        }
    }
}
