package com.silencelee.agent.mtk;

/**
 * 信号源切换规格的纯 Java 测试。
 */
public final class SourceSwitchSpecTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        allowedInputs();
        rejectsUnknownInputs();
        commandShape();
        startActivityResultCodes();

        System.out.println((failed == 0 ? "OK: " : "FAILED: ")
                + passed + " source switch spec tests passed"
                + (failed == 0 ? "" : ", " + failed + " failed"));
        if (failed != 0) System.exit(1);
    }

    private static void allowedInputs() {
        for (int input : new int[]{23, 24, 29, 30}) {
            SourceSwitchSpec.validateInput(input);
        }
    }

    private static void rejectsUnknownInputs() {
        for (int input : new int[]{-1, 0, 22, 25, 28, 31, 34, 99}) {
            boolean rejected = false;
            try {
                SourceSwitchSpec.validateInput(input);
            } catch (IllegalArgumentException expected) {
                rejected = true;
            }
            check("rejects input " + input, rejected);
        }
    }

    private static void commandShape() {
        check("action fixed", "com.xiaomi.mitv.tvplayer.EXTSRC_PLAY".equals(SourceSwitchSpec.ACTION));
        check("component fixed",
                "com.xiaomi.mitv.tvplayer/com.xiaomi.mitv.tvplayer.ExternalSourceActivity"
                        .equals(SourceSwitchSpec.COMPONENT));
        check("op fixed", "sourceSwitch".equals(SourceSwitchSpec.OP));
    }

    private static void startActivityResultCodes() {
        for (int code : new int[]{0, 2, 3}) {
            check("accepts result " + code, SourceSwitchSpec.isStartActivitySuccess(code));
        }
        for (int code : new int[]{-1, 1, 102}) {
            check("rejects result " + code, !SourceSwitchSpec.isStartActivitySuccess(code));
        }
    }

    private static void check(String label, boolean condition) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + label);
        }
    }
}
