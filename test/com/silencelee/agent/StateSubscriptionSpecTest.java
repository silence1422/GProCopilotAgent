package com.silencelee.agent;

/** StateSubscriptionSpec：volume/muted 轮询触发与单订 muted 发送规则。 */
public final class StateSubscriptionSpecTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        check(StateSubscriptionSpec.shouldPoll(true, false), "订阅 volume 触发轮询");
        check(StateSubscriptionSpec.shouldPoll(false, true), "单订 muted 触发轮询");
        check(StateSubscriptionSpec.shouldPoll(true, true), "同时订阅触发轮询");
        check(!StateSubscriptionSpec.shouldPoll(false, false), "均未订阅不轮询");

        check(StateSubscriptionSpec.shouldSendVolume(true, true), "volume 订阅发送 volume");
        check(!StateSubscriptionSpec.shouldSendVolume(true, false), "仅 muted 不发送 volume");
        check(!StateSubscriptionSpec.shouldSendVolume(false, true), "非音量广播不发送 volume");

        check(StateSubscriptionSpec.shouldSendMuted(true, true, false),
                "volume 订阅保留 muted 兼容行为");
        check(StateSubscriptionSpec.shouldSendMuted(true, false, true),
                "单订 muted 发送 muted");
        check(!StateSubscriptionSpec.shouldSendMuted(true, false, false),
                "无订阅不发送 muted");
        check(!StateSubscriptionSpec.shouldSendMuted(false, true, true),
                "非音量广播不发送 muted");

        System.out.println("StateSubscriptionSpecTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void check(boolean condition, String name) {
        if (condition) passed++;
        else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }
}
