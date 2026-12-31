package com.silencelee.agent;

import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.Callable;

/**
 * Agent 侧的 JNI 读写门面。
 *
 * 通过常驻 MtkDaemon 执行 JNI 请求，返回 via / transact / raw / note。
 * 侧车调用统一委托给 AgentService 注入的 {@link SidecarInvoker}（与
 * daemonRequest 共用同一入口与超时口径）；pq.refresh 仍走 TvServiceExecutor。
 *
 * 读写 key、数值和 update 都由 {@link JniWriteWhitelist} 校验；daemon 侧会
 * 用同一份白名单再校验一次，客户端不能传任意命令。
 */
final class TvServiceJni {
    private static final int MAX_BATCH_KEYS = 64;

    /** 统一侧车调用入口：由 AgentService 注入，指向 MtkDaemonClient.request。 */
    interface SidecarInvoker {
        JSONObject request(JSONObject request, long timeoutMs) throws Exception;
    }
    /** 固定广播，不接受客户端参数；用于 JNI 写入后的 PQ 刷新。 */
    private static final String PQ_REFRESH_COMMAND =
            "sh -c eval${IFS}am${IFS}broadcast${IFS}-a${IFS}"
                    + "com.xiaomi.mitv.action.PIC_MODE_CHANGED${IFS}"
                    + "--ei${IFS}picmode${IFS}7";

    private final TvServiceExecutor executor;
    private final SidecarInvoker sidecar;

    static final class Result {
        final String via;
        final boolean transact;
        final String raw;
        final String note;

        Result(String via, boolean transact, String raw, String note) {
            this.via = via;
            this.transact = transact;
            this.raw = raw;
            this.note = note;
        }
    }

    TvServiceJni(TvServiceExecutor executor, SidecarInvoker sidecar) {
        this.executor = executor;
        this.sidecar = sidecar;
    }

    Result get(String key, String mode) {
        if (!JniWriteWhitelist.isReadKey(key)) {
            throw new IllegalArgumentException("jni key not whitelisted");
        }
        JSONObject request = request("get");
        put(request, "key", key);
        return call(request);
    }

    Result set(String key, int value, int update, String mode) {
        JniWriteWhitelist.Write write = JniWriteWhitelist.validateSet(key, value, update);
        JSONObject request = request("set");
        put(request, "key", write.key);
        put(request, "value", write.value);
        put(request, "upd", write.update);
        return call(request);
    }

    Result setColorGains(int red, int green, int blue, String mode) {
        JniWriteWhitelist.validateColorGains(red, green, blue);
        JSONObject request = request("colorGains");
        put(request, "red", red);
        put(request, "green", green);
        put(request, "blue", blue);
        return call(request);
    }

    Result setHdrToneMapping(int value, int update, String mode) {
        JniWriteWhitelist.validateHdrToneMapping(value, update);
        JSONObject request = request("hdrToneMapping");
        put(request, "value", value);
        put(request, "upd", update);
        return call(request);
    }

    /**
     * JNI 写入后刷新 PQ。命令是固定字面量，不经过客户端参数；仍走 TvService 的
     * system uid 执行 `am broadcast`，避免占用 daemon 的串行 MTK 线程。
     */
    Result refreshPq(String mode) {
        TvServiceExecutor.Result result =
                executor.exec(PQ_REFRESH_COMMAND, mode, 5);
        if (!result.transact) {
            String note = result.note;
            if (note == null || note.isEmpty()) note = "pq refresh did not transact";
            throw new IllegalStateException(note);
        }
        return new Result(result.via, true, result.output, result.note);
    }

    Result batchGet(List<String> keys, String mode) {
        if (keys.isEmpty() || keys.size() > MAX_BATCH_KEYS) {
            throw new IllegalArgumentException("invalid jni batch size");
        }
        JSONObject request = request("batchGet");
        org.json.JSONArray array = new org.json.JSONArray();
        for (String key : keys) {
            if (!JniWriteWhitelist.isReadKey(key)) {
                throw new IllegalArgumentException("jni key not whitelisted: " + key);
            }
            array.put(key);
        }
        put(request, "keys", array);
        return call(request);
    }

    private static JSONObject request(String op) {
        JSONObject request = new JSONObject();
        put(request, "op", op);
        return request;
    }

    private static void put(JSONObject target, String key, Object value) {
        try {
            target.put(key, value);
        } catch (Exception e) {
            throw new IllegalStateException("bad jni request", e);
        }
    }

    /**
     * 一次 daemon 调用。传输失败、daemon ok=false 或 transact=false 都抛异常，
     * 由 V3 会话层转成 LAN 顶层 ok=false（note 作为错误文案）；raw 原样透传。
     */
    private Result call(JSONObject request) {
        return call(() -> sidecar.request(request, MtkDaemonRequestSpec.JNI_TIMEOUT_MS));
    }

    private Result call(Callable<JSONObject> request) {
        JSONObject response;
        try {
            response = request.call();
        } catch (Exception e) {
            String message = e.getClass().getSimpleName();
            if (e.getMessage() != null && !e.getMessage().isEmpty()) {
                message += ": " + e.getMessage();
            }
            throw new IllegalStateException(message, e);
        }
        if (!response.optBoolean("ok", false)) {
            String error = response.optString("error", "jni failed");
            throw new IllegalStateException(error);
        }
        if (response.has("transact") && !response.optBoolean("transact", true)) {
            String note = response.optString("note", "");
            if (note.isEmpty()) note = response.optString("error", "");
            throw new IllegalStateException(
                    note.isEmpty() ? "jni did not transact" : note);
        }
        return new Result("daemon", true, response.optString("raw", ""), "");
    }
}
