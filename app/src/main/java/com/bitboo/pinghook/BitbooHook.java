package com.bitboo.pinghook;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed 入口：只做抓数据 + 落盘。
 *
 * 目标: com.omer.bitboo / com.omer.bitboo.MainActivity / bitbooPingTcp(Object[])
 * 用户操作: 在 Bitboo 里点节点延迟测试 → 本模块把解密结果写文件 →
 *           打开 BitbooPingHook 即可看到并复制。
 *
 * 落盘路径（写入时都 chmod 644，保证别的 uid 能读）:
 *   1) /data/local/tmp/bitboo_pinghook.json      ← 首选（dir 771，可读）
 *   2) /sdcard/Download/bitboo_pinghook.json     ← 备选（需要 MANAGE_EXTERNAL_STORAGE 才能被读）
 *   3) /data/data/com.omer.bitboo/shared_prefs/bitboo_pinghook.xml  ← 只给 Bitboo 自己用
 *
 * 注意：这里不能用 static final Handler 的初始化，也没用悬浮窗 —— 只有抓和写。
 */
public class BitbooHook implements IXposedHookLoadPackage {

    static final String TAG = "BitbooPingHook";
    static final String TARGET_PKG = "com.omer.bitboo";
    static final String HOOK_CLASS = "com.omer.bitboo.MainActivity";
    static final String HOOK_METHOD = "bitbooPingTcp";

    private static volatile Context appCtx;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        dlog("==== handleLoadPackage pkg=" + lpparam.packageName
                + " proc=" + lpparam.processName
                + " firstApp=" + lpparam.isFirstApplication);

        Class<?> clazz;
        try {
            clazz = XposedHelpers.findClass(HOOK_CLASS, lpparam.classLoader);
        } catch (Throwable t) {
            dlog("class not found " + HOOK_CLASS + " : " + t);
            return;
        }

        try {
            appCtx = (Context) XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentApplication");
        } catch (Throwable t) {
            dlog("currentApplication failed " + t);
        }

        for (Method m : clazz.getDeclaredMethods()) {
            if (m.getName().equals(HOOK_METHOD)) dlog("candidate " + m);
        }

        try {
            XposedHelpers.findAndHookMethod(clazz, HOOK_METHOD, Object[].class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object[] args = (Object[]) param.args[0];
                                int n = harvest(args);
                                dlog("ping captured=" + n);
                            } catch (Throwable t) {
                                dlog("hook err " + Log.getStackTraceString(t));
                            }
                        }
                    });
            dlog("hooked " + HOOK_CLASS + "." + HOOK_METHOD + "(Object[])");
        } catch (Throwable t) {
            dlog("hook failed " + Log.getStackTraceString(t));
        }
    }

    static int harvest(Object[] args) throws Exception {
        if (args == null) return 0;
        JSONArray nodes = new JSONArray();
        int captured = 0;

        for (Object arg : args) {
            if (arg == null) continue;
            JSONArray arr = tryParseArray(arg.toString());
            if (arr == null) continue;

            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String settings = o.optString("settings", "");
                if (settings.isEmpty()) continue;

                String name = o.optString("name", "node-" + o.optString("id"));
                JSONObject node = new JSONObject();
                node.put("id", o.optString("id"));
                node.put("name", name);
                node.put("country", o.optString("contry", o.optString("country", "")));

                String plain = Crypto.decryptSettings(settings);
                if (plain == null) {
                    node.put("error", "decrypt_failed");
                    nodes.put(node);
                    continue;
                }
                node.put("plain", plain);

                try {
                    NodeConverter.Result r = NodeConverter.convert(plain, name);
                    if (r != null) {
                        node.put("proto", r.proto);
                        node.put("share", r.share);
                        node.put("clash", r.clash);
                    } else {
                        node.put("error", "unsupported_type");
                    }
                } catch (Throwable t) {
                    node.put("error", t.toString());
                }
                nodes.put(node);
                captured++;
            }
        }

        if (captured == 0) return 0;

        JSONObject root = new JSONObject();
        root.put("ts", System.currentTimeMillis());
        root.put("package", TARGET_PKG);
        root.put("count", captured);
        root.put("nodes", nodes);

        save(root.toString());
        return captured;
    }

    private static JSONArray tryParseArray(String s) {
        String t = s.trim();
        try {
            return new JSONArray(t);
        } catch (Throwable ignored) {
        }
        try {
            JSONArray arr = new JSONArray();
            arr.put(new JSONObject(t));
            return arr;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void save(String json) {
        byte[] data = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);

        String[] paths = {
                "/data/local/tmp/bitboo_pinghook.json",
                "/sdcard/Download/bitboo_pinghook.json",
                "/sdcard/bitboo_pinghook.json",
                "/data/data/com.omer.bitboo/files/bitboo_pinghook.json"
        };

        for (String p : paths) {
            try {
                File f = new File(p);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(data);
                fos.close();
                try {
                    Runtime.getRuntime().exec(new String[]{"chmod", "644", p}).waitFor();
                } catch (Throwable ignored) {
                }
                dlog("wrote " + p + " (" + data.length + "B)");
            } catch (Throwable e) {
                dlog("write " + p + " failed: " + e);
            }
        }
    }

    private static void dlog(String msg) {
        XposedBridge.log(TAG + ": " + msg);
        String line = System.currentTimeMillis() + " " + msg + "\n";
        String[] paths = {
                "/data/local/tmp/bitboo_hook_debug.log",
                "/data/data/com.omer.bitboo/files/bitboo_hook_debug.log"
        };
        for (String p : paths) {
            try {
                File f = new File(p);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileOutputStream fos = new FileOutputStream(f, true);
                fos.write(line.getBytes("UTF-8"));
                fos.close();
                try {
                    Runtime.getRuntime().exec(new String[]{"chmod", "644", p}).waitFor();
                } catch (Throwable ignored) {
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
