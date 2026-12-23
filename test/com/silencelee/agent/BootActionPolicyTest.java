package com.silencelee.agent;

/** BootActionPolicy：开机/升级/STR 唤醒广播的动作判定。 */
public final class BootActionPolicyTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        check("boot completed", BootActionPolicy.shouldStartService(
                "android.intent.action.BOOT_COMPLETED"));
        check("my package replaced", BootActionPolicy.shouldStartService(
                "android.intent.action.MY_PACKAGE_REPLACED"));
        check("mitv str wake", BootActionPolicy.shouldStartService(
                "mitv.action.STR_BOOT_COMPLETED"));
        check("null ignored", !BootActionPolicy.shouldStartService(null));
        check("empty ignored", !BootActionPolicy.shouldStartService(""));
        check("unrelated action ignored", !BootActionPolicy.shouldStartService(
                "android.intent.action.SCREEN_ON"));
        check("action match is case-sensitive", !BootActionPolicy.shouldStartService(
                "MITV.ACTION.STR_BOOT_COMPLETED"));

        System.out.println("BootActionPolicyTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }
}
