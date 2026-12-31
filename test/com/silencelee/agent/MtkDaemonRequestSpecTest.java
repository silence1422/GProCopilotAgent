package com.silencelee.agent;

/** MtkDaemonRequestSpec：侧车请求超时与宿主超时不倒挂。 */
public final class MtkDaemonRequestSpecTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        check(MtkDaemonRequestSpec.JNI_TIMEOUT_MS == 10_000L, "jni.* 侧车超时 10s");
        check(MtkDaemonRequestSpec.LIGHT_TIMEOUT_MS == 10_000L, "light.set 侧车超时 10s");
        check(MtkDaemonRequestSpec.VIDEO_INFO_TIMEOUT_MS == 4_000L, "video.info 侧车超时 4s");
        check(MtkDaemonRequestSpec.SOUND_GET_TIMEOUT_MS == 6_000L, "soundEffectGet 侧车超时 6s");
        check(MtkDaemonRequestSpec.SOUND_SET_TIMEOUT_MS == 8_000L, "soundEffectSet 侧车超时 8s");
        check(MtkDaemonRequestSpec.USB_C_TIMEOUT_MS == 10_000L, "usbCSet 侧车超时 10s");
        check(MtkDaemonRequestSpec.SOURCE_SWITCH_TIMEOUT_MS == 10_000L,
                "source.switch 侧车超时 10s");
        check(MtkDaemonRequestSpec.DESKTOP_PROBE_TIMEOUT_MS == 4_000L,
                "desktopActive 探测超时 4s");

        // 对齐宿主命令超时（12s / 5s / 10s / 12s / 15s），不得倒挂
        check(MtkDaemonRequestSpec.JNI_TIMEOUT_MS < 12_000L, "jni 侧车 10s < 宿主 12s");
        check(MtkDaemonRequestSpec.LIGHT_TIMEOUT_MS < 12_000L, "light 侧车 10s < 宿主 12s");
        check(MtkDaemonRequestSpec.VIDEO_INFO_TIMEOUT_MS < 5_000L, "video 侧车 4s < 宿主 5s");
        check(MtkDaemonRequestSpec.SOUND_GET_TIMEOUT_MS < 10_000L, "soundGet 6s < 宿主 10s");
        check(MtkDaemonRequestSpec.SOUND_SET_TIMEOUT_MS < 12_000L, "soundSet 8s < 宿主 12s");
        check(MtkDaemonRequestSpec.USB_C_TIMEOUT_MS < 15_000L, "usbC 10s < 宿主 15s");
        check(MtkDaemonRequestSpec.SOURCE_SWITCH_TIMEOUT_MS < 15_000L,
                "source.switch 10s < 宿主 15s");

        System.out.println("MtkDaemonRequestSpecTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void check(boolean condition, String name) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }
}
