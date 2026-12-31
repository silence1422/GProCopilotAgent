package com.silencelee.agent.mtk;

import android.content.Intent;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * 以 system uid（system_app 域）拉起 tvplayer 的 ExternalSourceActivity。
 *
 * 实测约束：
 * 1. daemon 在 system_app 域下无法通过 shell 生效（直接 ProcessBuilder 执行
 *    /system/bin/am 或 /system/bin/cmd 都会无输出 exit=255）；
 * 2. 通过 ActivityThread.systemMain() 的系统 Context 调 startActivity 会因
 *    IApplicationThread pid=-1 被 ActivityTaskManager 拒绝；
 * 3. 直接反射 IActivityManager.startActivityAsUserWithFeature，caller=null、
 *    callingPackage="android"，走 binder 直达 AMS（与 am 命令同一入口）。
 */
final class SourceSwitchBridge {
    private static final String TAG = "GProCopilotMtkDaemon";
    private static final String CALLING_PACKAGE = "android";
    private static final int FLAGS =
            Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK;

    private SourceSwitchBridge() {
    }

    static void start(int input) throws Exception {
        Intent intent = new Intent(SourceSwitchSpec.ACTION);
        intent.setClassName(SourceSwitchSpec.PACKAGE, SourceSwitchSpec.ACTIVITY);
        intent.putExtra("input", input);
        intent.addFlags(FLAGS);

        Object activityManager = Class.forName("android.app.ActivityManager")
                .getMethod("getService").invoke(null);
        if (activityManager == null) {
            throw new IllegalStateException("ActivityManager service unavailable");
        }
        Method target = null;
        for (Method method : activityManager.getClass().getMethods()) {
            if ("startActivityAsUserWithFeature".equals(method.getName())
                    && method.getParameterTypes().length == 12) {
                target = method;
                break;
            }
        }
        if (target == null) {
            throw new IllegalStateException("startActivityAsUserWithFeature unavailable");
        }
        Log.i(TAG, "sourceSwitch startActivityAsUserWithFeature input=" + input);
        Object raw = target.invoke(activityManager,
                null,                  // IApplicationThread caller
                CALLING_PACKAGE,       // String callingPackage
                null,                  // String callingFeatureId
                intent,                // Intent
                null,                  // String resolvedType
                null,                  // IBinder resultTo
                null,                  // String resultWho
                0,                     // int requestCode
                FLAGS,                 // int flags
                null,                  // ProfilerInfo profilerInfo
                null,                  // Bundle options
                0);                    // int userId
        int result = raw instanceof Integer ? (Integer) raw : Integer.MIN_VALUE;
        Log.i(TAG, "sourceSwitch result=" + result);
        if (!SourceSwitchSpec.isStartActivitySuccess(result)) {
            throw new IllegalStateException("startActivity failed, result=" + result);
        }
    }
}
