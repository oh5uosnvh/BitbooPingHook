package com.bitboo.pinghook;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * 接收 hook 进程发来的事件（显式广播，不走文件权限）。
 *
 * type:
 *   hello  → hook 已加载进 Bitboo 进程
 *   hooked → 找到并挂上了 bitbooPingTcp
 *   result → 抓到并解密完的结果 JSON
 *   log    → 诊断日志行
 */
public class ResultReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.bitboo.pinghook.EVENT";
    static final String PREFS = "hook_events";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String type = intent.getStringExtra("type");
        String payload = intent.getStringExtra("payload");
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();

        if ("hello".equals(type)) {
            sp.edit().putLong("helloAt", now).putString("helloInfo", payload).apply();
        } else if ("hooked".equals(type)) {
            sp.edit().putLong("hookedAt", now).putString("hookedInfo", payload).apply();
        } else if ("result".equals(type)) {
            sp.edit().putLong("resultAt", now).putString("result", payload).apply();
        } else if ("log".equals(type)) {
            String old = sp.getString("log", "");
            String line = now + " " + payload + "\n";
            if (old.length() > 8000) old = old.substring(old.length() - 8000);
            sp.edit().putString("log", old + line).apply();
        }
    }
}
