package com.silencelee.agent;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * hello 能力位清单的纯 Java 测试。
 */
public final class AgentFeatureFlagsTest {
    private static int passed;
    private static int failed;

    /** 与 Mac 端 MonitorCapabilities 契约对齐的完整能力位集合。 */
    private static final String[] EXPECTED = {
            "backlightRamp",
            "jniExec",
            "jniWrite",
            "pqRefresh",
            "sourceSwitch",
            "stateEvents",
            "colorfulLed",
            "soundEffect",
            "usbCControl",
            "systemSettings",
            "videoSignal",
            "frontSightRefresh",
            "powerSleep",
    };

    public static void main(String[] args) {
        check(AgentFeatureFlags.FLAGS.length == EXPECTED.length, "hello 能力位数量为 13");
        Set<String> actual = new HashSet<>(Arrays.asList(AgentFeatureFlags.FLAGS));
        Set<String> expected = new HashSet<>(Arrays.asList(EXPECTED));
        check(actual.size() == AgentFeatureFlags.FLAGS.length, "hello 能力位无重复");
        check(actual.equals(expected), "hello 能力位集合完整且无遗漏/改名");
        for (String flag : EXPECTED) {
            check(AgentFeatureFlags.isDeclared(flag), "hello 声明 " + flag);
        }
        check(AgentFeatureFlags.isDeclared(VideoSignalSpec.CAPABILITY), "能力名与规格一致");
        check(!AgentFeatureFlags.isDeclared("nonexistent"), "未知能力不声明");
        check(!AgentFeatureFlags.isDeclared(null), "null 安全");

        System.out.println((failed == 0 ? "OK: " : "FAILED: ")
                + passed + " agent feature flag tests passed"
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
