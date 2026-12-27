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
 * LSPosed 入口 —— 只负责抓数据。
 *
 * 目标: com.omer.bitboo / com.omer.bitboo.MainActivity / bitbooPingTcp(Object[])
 *
 * 悬浮窗在「模块自己的进程」里（OverlayService）—— 因为
 * TYPE_APPLICATION_OVERLAY 判的是创建窗口那一方 uid 的权限；
 * 在 Bitboo 进程里 addView 查的是 Bitboo 的权限，用户给模块授权也没用。
 *
 * 抓到数据后只做一件事：写文件
 *   1) /data/data/com.omer.bitboo/shared_prefs/bitboo_pinghook.xml  (world-readable, 手工写 XML)
 *   2) /sdcard/Download/bitboo_pinghook.json
 *   3) /sdcard/Download/bitboo_hook_debug.log  （排查用）
 */
public class BitbooHook implements IXposedHookLoadPackage {

    static final String TAG = "BitbooPingHook";
    static final String TARGET_PKG = "com.omer.bitboo";
    static final String HOOK_CLASS = "com.omer.bitboo.MainActivity";
    static final String HOOK_METHOD = "bitbooPingTcp";
    static final String PREFS_NAME = "bitboo_pinghook";
    static final String KEY_RESULT = "result";

    private static volatile Context appCtx;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        dlog("loaded pkg " + lpparam.packageName + " proc=" + lpparam.processName);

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
        dlog("appCtx=" + appCtx);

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
        boolean written = false;

        // 1) 手工写 SharedPreferences XML —— MODE_WORLD_READABLE 在 Android 7+ 会抛
        //    SecurityException，所以不能走 getSharedPreferences。
        //    OverlayService 读的就是这个文件。
        try {
            Context ctx = appCtx;
            if (ctx != null) {
                File dir = new File("/data/data/com.omer.bitboo/shared_prefs");
                if (dir.exists() || dir.mkdirs()) {
                    File f = new File(dir, PREFS_NAME + ".xml");
                    String xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n"
                            + "<map>\n"
                            + "    <string name=\"" + KEY_RESULT + "\">" + esc(json) + "</string>\n"
                            + "    <long name=\"updatedAt\" value=\"" + System.currentTimeMillis() + "\" />\n"
                            + "</map>\n";
                    FileOutputStream fos = new FileOutputStream(f);
                    fos.write(xml.getBytes("UTF-8"));
                    fos.close();
                    // 让别的 App（我们的 OverlayService）能读
                    try {
                        Runtime.getRuntime().exec(new String[]{"chmod", "644", f.getAbsolutePath()}).waitFor();
                    } catch (Throwable ignored) {
                    }
                    try {
                        Runtime.getRuntime().exec(new String[]{"chmod", "755", dir.getAbsolutePath()}).waitFor();
                    } catch (Throwable ignored) {
                    }
                    dlog("wrote prefs xml " + f + " len=" + xml.length());
                    written = true;
                }
            }
        } catch (Throwable t) {
            dlog("prefs xml fail " + t);
        }

        // 2) sdcard 备份
        String[] paths = {
                "/sdcard/Download/bitboo_pinghook.json",
                "/sdcard/bitboo_pinghook.json",
                "/data/local/tmp/bitboo_pinghook.json"
        };
        for (String p : paths) {
            try {
                FileOutputStream fos = new FileOutputStream(p);
                fos.write(json.getBytes("UTF-8"));
                fos.close();
                dlog("wrote " + p);
                written = true;
                break;
            } catch (Throwable e) {
                dlog("write " + p + " failed: " + e);
            }
        }

        if (!written) dlog("NO OUTPUT PATH WRITABLE");
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    private static void dlog(String msg) {
        XposedBridge.log(TAG + ": " + msg);
        try {
            File f = new File("/sdcard/Download/bitboo_hook_debug.log");
            FileOutputStream fos = new FileOutputStream(f, true);
            fos.write((System.currentTimeMillis() + " " + msg + "\n").getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {
        }
    }
}
