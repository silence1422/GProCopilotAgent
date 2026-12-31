package com.silencelee.agent.mtk;

/**
 * 信号源切换规格（纯 Java，不依赖 Android / org.json）。
 *
 * 目标 action / 组件 / extra 固定，只允许 4 个已知输入源编号。
 */
public final class SourceSwitchSpec {
    public static final String OP = "sourceSwitch";
    public static final String ACTION = "com.xiaomi.mitv.tvplayer.EXTSRC_PLAY";
    public static final String PACKAGE = "com.xiaomi.mitv.tvplayer";
    public static final String ACTIVITY =
            "com.xiaomi.mitv.tvplayer.ExternalSourceActivity";
    public static final String COMPONENT = PACKAGE + "/" + ACTIVITY;
    /** tvplayer 退出桌面态时使用的 EXT_SRC 枚举值：23 HDMI1 / 24 HDMI2 / 29 DP / 30 USB-C。 */
    private static final int[] ALLOWED_INPUTS = {23, 24, 29, 30};

    private SourceSwitchSpec() {
    }

    /** 仅允许 23 HDMI1 / 24 HDMI2 / 29 DP / 30 USB-C 这 4 个输入源编号。 */
    public static void validateInput(int input) {
        for (int allowed : ALLOWED_INPUTS) {
            if (allowed == input) return;
        }
        throw new IllegalArgumentException("unsupported input: " + input);
    }

    /** ActivityManager.START_SUCCESS / START_TASK_TO_FRONT / START_DELIVERED_TO_TOP。 */
    public static boolean isStartActivitySuccess(int resultCode) {
        return resultCode == 0 || resultCode == 2 || resultCode == 3;
    }
}
