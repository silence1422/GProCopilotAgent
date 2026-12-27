package com.silencelee.agent;

/**
 * power.sleep 的源校验与冷却去抖纯 Java 测试。
 */
public final class PowerSleepSpecTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        check(PowerSleepSpec.decide("30", "0", 30) == PowerSleepSpec.Decision.ALLOW,
                "USB-C 且未投屏时放行");
        check(PowerSleepSpec.decide(" 30 ", null, 30) == PowerSleepSpec.Decision.ALLOW,
                "允许首尾空白与缺失投屏键");
        check(PowerSleepSpec.decide("23", "0", 30) == PowerSleepSpec.Decision.SKIP,
                "HDMI1 不放行");
        check(PowerSleepSpec.decide("24", "0", 30) == PowerSleepSpec.Decision.SKIP,
                "HDMI2 不放行");
        check(PowerSleepSpec.decide("29", "0", 30) == PowerSleepSpec.Decision.SKIP,
                "DP 不放行");
        check(PowerSleepSpec.decide("34", "0", 30) == PowerSleepSpec.Decision.SKIP,
                "桌面状态不放行");
        check(PowerSleepSpec.decide(null, "0", 30) == PowerSleepSpec.Decision.SKIP,
                "读取为 null 时 Fail-Closed");
        check(PowerSleepSpec.decide("", "0", 30) == PowerSleepSpec.Decision.SKIP,
                "空串时 Fail-Closed");
        check(PowerSleepSpec.decide("abc", "0", 30) == PowerSleepSpec.Decision.SKIP,
                "解析失败时 Fail-Closed");
        check(PowerSleepSpec.decide("30x", "0", 30) == PowerSleepSpec.Decision.SKIP,
                "尾随非数字时 Fail-Closed");
        check(PowerSleepSpec.decide("30", "1", 30) == PowerSleepSpec.Decision.SKIP,
                "全屏投屏不放行");
        check(PowerSleepSpec.decide("30", "2", 30) == PowerSleepSpec.Decision.SKIP,
                "画中画投屏不放行");
        check(PowerSleepSpec.decide("30", "0", 23) == PowerSleepSpec.Decision.SKIP,
                "目标源不匹配不放行");
        check(PowerSleepSpec.parseStrictInt("30").intValue() == 30, "解析正常数字");
        check(PowerSleepSpec.parseStrictInt(null) == null, "null 安全");
        check(PowerSleepSpec.parseStrictInt("2147483648") == null, "越界整数拒绝");

        PowerSleepSpec.Cooldown bootZero = new PowerSleepSpec.Cooldown();
        check(bootZero.tryAcquire(0L), "elapsedRealtime=0 首次放行");
        check(!bootZero.tryAcquire(100L), "开机后冷却期内拒绝");
        PowerSleepSpec.Cooldown bootEarly = new PowerSleepSpec.Cooldown();
        check(bootEarly.tryAcquire(2_999L), "开机不足 3 秒首次放行");
        check(!bootEarly.tryAcquire(3_000L), "开机后 3 秒内仍拒绝");

        PowerSleepSpec.Cooldown cooldown = new PowerSleepSpec.Cooldown();
        check(cooldown.tryAcquire(1_000L), "首次放行");
        check(!cooldown.tryAcquire(1_500L), "冷却期内拒绝");
        check(!cooldown.tryAcquire(3_999L), "3 秒内仍拒绝");
        check(cooldown.tryAcquire(4_000L), "满 3 秒后再次放行");
        cooldown.reset();
        check(cooldown.tryAcquire(4_100L), "reset 后可立即放行");
        PowerSleepSpec.Cooldown zero = new PowerSleepSpec.Cooldown(0);
        check(zero.tryAcquire(1L) && zero.tryAcquire(1L), "0 窗口不阻断");

        // 并发进入冷却门：同一时间窗内必须只放行一次。
        PowerSleepSpec.Cooldown concurrent = new PowerSleepSpec.Cooldown();
        java.util.concurrent.CountDownLatch gate = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger allowed = new java.util.concurrent.atomic.AtomicInteger();
        Thread[] workers = new Thread[8];
        for (int i = 0; i < workers.length; i++) {
            workers[i] = new Thread(() -> {
                try {
                    gate.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (concurrent.tryAcquire(5_000L)) allowed.incrementAndGet();
            });
            workers[i].start();
        }
        gate.countDown();
        for (Thread worker : workers) {
            try {
                worker.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        check(allowed.get() == 1, "冷却门并发调用仅放行一次");

        System.out.println((failed == 0 ? "OK: " : "FAILED: ")
                + passed + " power sleep spec tests passed"
                + (failed == 0 ? "" : ", " + failed + " failed"));
        if (failed != 0) System.exit(1);
    }

    private static void check(boolean condition, String label) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + label);
        }
    }
}
