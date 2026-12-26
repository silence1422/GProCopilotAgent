package com.silencelee.agent;

public final class UnmuteRestoreTest {
    private static int[] sleeps;

    private static void resetSleeps() {
        sleeps = new int[] {0};
    }

    private static UnmuteRestore.Sleeper sleeper() {
        return millis -> {
            if (millis != UnmuteRestore.STEP_MS) {
                throw new AssertionError("unexpected sleep step: " + millis);
            }
            sleeps[0]++;
        };
    }

    public static void main(String[] args) throws Exception {
        int passed = 0;

        // 1. 首读即已恢复：0 次 sleep。
        resetSleeps();
        int[] volumes1 = {40};
        boolean[] muted1 = {false};
        int result1 = UnmuteRestore.awaitRestored(() -> volumes1[0], () -> muted1[0],
                true, sleeper());
        if (result1 != 40 || sleeps[0] != 0) {
            throw new AssertionError("first-read restore: result=" + result1 + " sleeps=" + sleeps[0]);
        }
        passed++;

        // 2. 第 2-3 次轮询恢复非零音量（未静音但音量为 0 时仍继续等待）。
        resetSleeps();
        int[] calls2 = {0};
        int[] volumes2 = {0, 0, 40};
        boolean[] muted2 = {true, false, false};
        int result2 = UnmuteRestore.awaitRestored(
                () -> volumes2[Math.min(calls2[0], volumes2.length - 1)],
                () -> muted2[Math.min(calls2[0]++, muted2.length - 1)],
                true, sleeper());
        if (result2 != 40 || sleeps[0] != 2) {
            throw new AssertionError("second/third poll restore: result=" + result2 + " sleeps=" + sleeps[0]);
        }
        passed++;

        // 3. 静音前音量为 0：解除静音即退出（1 次 sleep），不因 volume == 0 跑满超时。
        resetSleeps();
        int[] calls3 = {0};
        boolean[] muted3 = {true, false};
        int result3 = UnmuteRestore.awaitRestored(
                () -> 0,
                () -> muted3[Math.min(calls3[0]++, muted3.length - 1)],
                false, sleeper());
        if (result3 != 0 || sleeps[0] != 1) {
            throw new AssertionError("zero-volume unmute: result=" + result3 + " sleeps=" + sleeps[0]);
        }
        passed++;

        // 4. 超过上限后兜底返回，不死循环：250ms / 15ms 步长下最多 16 次 sleep
        //    （240ms），下一次 15ms sleep 会超过 250ms 上限。
        resetSleeps();
        int result4 = UnmuteRestore.awaitRestored(() -> 0, () -> true, true, sleeper());
        if (result4 != 0 || sleeps[0] != 16
                || sleeps[0] * UnmuteRestore.STEP_MS > UnmuteRestore.TIMEOUT_MS
                || (sleeps[0] + 1) * UnmuteRestore.STEP_MS <= UnmuteRestore.TIMEOUT_MS) {
            throw new AssertionError("timeout fallback: result=" + result4 + " sleeps=" + sleeps[0]);
        }
        passed++;

        // 5. 音量非零但仍处于静音态时必须继续等待解静音。
        resetSleeps();
        int[] calls5 = {0};
        boolean[] muted5 = {true, false};
        int result5 = UnmuteRestore.awaitRestored(
                () -> 40,
                () -> muted5[Math.min(calls5[0]++, muted5.length - 1)],
                true, sleeper());
        if (result5 != 40 || sleeps[0] != 1) {
            throw new AssertionError("muted with nonzero volume: result=" + result5 + " sleeps=" + sleeps[0]);
        }
        passed++;

        // 6. 状态迁移：先设为非零 -> 再显式置 0 -> 静音/取消静音走快速退出。
        int state = UnmuteRestore.afterExplicitVolumeSet(20, 20);
        if (state != 20) throw new AssertionError("set 20 state=" + state);
        state = UnmuteRestore.afterExplicitVolumeSet(0, 0);
        if (state != -1) throw new AssertionError("set 0 state=" + state);
        state = UnmuteRestore.beforeMute(false, 0, state);
        if (state != -1) throw new AssertionError("beforeMute at 0 state=" + state);
        resetSleeps();
        int[] calls6 = {0};
        boolean[] muted6 = {true, false};
        int result6 = UnmuteRestore.awaitRestored(
                () -> 0,
                () -> muted6[Math.min(calls6[0]++, muted6.length - 1)],
                state > 0, sleeper());
        if (result6 != 0 || sleeps[0] != 1) {
            throw new AssertionError("zero-volume after set(0): result=" + result6 + " sleeps=" + sleeps[0]);
        }
        if (UnmuteRestore.onPolledVolume(0, true, 20) != 20) throw new AssertionError("poll muted keeps memory");
        if (UnmuteRestore.onPolledVolume(0, false, 20) != -1) throw new AssertionError("poll unmuted 0 clears memory");
        if (UnmuteRestore.onPolledVolume(30, false, -1) != 30) throw new AssertionError("poll nonzero updates");
        if (UnmuteRestore.beforeMute(false, 40, -1) != 40) throw new AssertionError("beforeMute captures nonzero");
        if (UnmuteRestore.beforeMute(true, 0, 40) != 40) throw new AssertionError("beforeMute already muted keeps memory");
        if (UnmuteRestore.afterExplicitVolumeSet(25, 25) != 25) throw new AssertionError("set 25 state");
        passed++;

        // 7. state 响应/state 事件的 lastNonZeroVolume 输出策略：
        // 非零音量会记录；静音期间保留；显式设 0 后清空（不再输出）。
        int memory = UnmuteRestore.afterExplicitVolumeSet(24, 24);
        if (memory != 24 || UnmuteRestore.reportedLastNonZero(memory) != 24) {
            throw new AssertionError("nonzero state reports 24: memory=" + memory
                    + " reported=" + UnmuteRestore.reportedLastNonZero(memory));
        }
        memory = UnmuteRestore.beforeMute(false, 24, memory);
        memory = UnmuteRestore.onPolledVolume(0, true, memory);
        if (memory != 24 || UnmuteRestore.reportedLastNonZero(memory) != 24) {
            throw new AssertionError("muted state preserves 24: memory=" + memory
                    + " reported=" + UnmuteRestore.reportedLastNonZero(memory));
        }
        memory = UnmuteRestore.afterExplicitVolumeSet(0, 0);
        if (memory != -1 || UnmuteRestore.reportedLastNonZero(memory) != -1) {
            throw new AssertionError("explicit 0 clears: memory=" + memory
                    + " reported=" + UnmuteRestore.reportedLastNonZero(memory));
        }
        if (UnmuteRestore.reportedLastNonZero(-1) != -1
                || UnmuteRestore.reportedLastNonZero(0) != -1) {
            throw new AssertionError("unknown memory must not be reported");
        }
        passed++;

        System.out.println("UnmuteRestoreTest: " + passed + " passed, 0 failed");
    }
}
