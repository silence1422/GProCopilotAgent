package com.silencelee.agent;

/**
 * 状态订阅的纯 Java 规格：volume / muted 共享同一轮询源，但可单独订阅 muted。
 */
public final class StateSubscriptionSpec {
    private StateSubscriptionSpec() {
    }

    /** 任一会话订阅 volume 或 muted 时都需要启动音量/静音轮询。 */
    public static boolean shouldPoll(boolean hasVolumeSubscriber, boolean hasMutedSubscriber) {
        return hasVolumeSubscriber || hasMutedSubscriber;
    }

    public static boolean shouldSendVolume(boolean includeVolume, boolean wantsVolume) {
        return includeVolume && wantsVolume;
    }

    /** volume 订阅保持旧行为（volume+muted 同发）；单订 muted 时也发送 muted。 */
    public static boolean shouldSendMuted(boolean includeVolume,
                                          boolean wantsVolume,
                                          boolean wantsMuted) {
        return includeVolume && (wantsVolume || wantsMuted);
    }
}
