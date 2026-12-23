package com.silencelee.agent;

/**
 * BootReceiver 的纯 Java 动作判定，便于不依赖 Android SDK 的单测覆盖。
 */
final class BootActionPolicy {
    static final String ACTION_BOOT_COMPLETED = "android.intent.action.BOOT_COMPLETED";
    static final String ACTION_MY_PACKAGE_REPLACED = "android.intent.action.MY_PACKAGE_REPLACED";
    /** 部分小米电视固件从 STR 唤醒时发送的私有广播。 */
    static final String ACTION_STR_BOOT_COMPLETED = "mitv.action.STR_BOOT_COMPLETED";

    private BootActionPolicy() {
    }

    static boolean shouldStartService(String action) {
        return ACTION_BOOT_COMPLETED.equals(action)
                || ACTION_MY_PACKAGE_REPLACED.equals(action)
                || ACTION_STR_BOOT_COMPLETED.equals(action);
    }
}
