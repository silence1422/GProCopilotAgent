package com.silencelee.agent;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/**
 * 显示器重启或 Agent 升级后启动前台服务，恢复对应变体的 TCP 入口。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !BootActionPolicy.shouldStartService(intent.getAction())) return;
        try {
            // 认证秘密不通过 Intent 传递；服务从 TokenStore 读取已配对凭据。
            Intent service = new Intent(context, AgentService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
        } catch (Exception t) {
            // ROM 后台启动限制 / stopped 边缘态可能抛出未捕获异常，记录后静默放弃，
            // 等待下一次系统广播或 Mac 侧 ADB 恢复兜底。
            Log.e(AgentService.TAG, "BootReceiver failed to start AgentService action="
                    + intent.getAction() + ": " + t.getClass().getSimpleName()
                    + ": " + t.getMessage(), t);
        }
    }
}
