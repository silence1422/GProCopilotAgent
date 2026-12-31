package com.silencelee.agent;

/**
 * Agent 发往 MtkDaemon 的请求超时口径（单一真源）。
 *
 * 与宿主命令超时对齐，避免「宿主 12s > 侧车客户端 5s < runSerial 20s」的倒挂：
 * - 宿主 12s 的 jni.* / light.set：侧车请求 10s；
 * - 宿主 5s 的 video.info：侧车请求 4s；
 * - 声音 / USB-C / source.switch 保持既有 6s / 8s / 10s / 10s。
 */
public final class MtkDaemonRequestSpec {
    public static final long JNI_TIMEOUT_MS = 10_000L;
    public static final long LIGHT_TIMEOUT_MS = 10_000L;
    public static final long VIDEO_INFO_TIMEOUT_MS = 4_000L;
    public static final long SOUND_GET_TIMEOUT_MS = 6_000L;
    public static final long SOUND_SET_TIMEOUT_MS = 8_000L;
    public static final long USB_C_TIMEOUT_MS = 10_000L;
    public static final long SOURCE_SWITCH_TIMEOUT_MS = 10_000L;
    public static final long DESKTOP_PROBE_TIMEOUT_MS = 4_000L;

    private MtkDaemonRequestSpec() {
    }
}
