package com.bitboo.pinghook;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed / Xposed 入口。
 *
 * 目标包: com.omer.bitboo
 * 类:    com.omer.bitboo.MainActivity
 * 方法:  bitbooPingTcp(Object[])
 *        （Flutter MethodChannel onMethodCall → MainActivity$2 → access$900 → bitbooPingTcp）
 *
 * 该方法收到的 args[0] = Object[]，每个元素是一段 JSON 字符串：
 *   [{"id":100056,"tag":"s_100056","settings":"<AES base64>","type":"share",
 *     "name":"香港-D-02","contry":"hk","ratelimit":5}, ...]
 *
 * 解密 settings → 转 share link + Clash proxy → 存：
 *   1) getSharedPreferences("bitboo_pinghook", MODE_WORLD_READABLE)  (导出 App 直接读)
 *   2) /sdcard/Download/bitboo_pinghook.json   (人工可看)
 */
public class BitbooHook implements IXposedHookLoadPackage {

    static final String TAG = "BitbooPingHook";
    static final String TARGET_PKG = "com.omer.bitboo";
    static final String HOOK_CLASS = "com.omer.bitboo.MainActivity";
    static final String HOOK_METHOD = "bitbooPingTcp";
    static final String PREFS_NAME = "bitboo_pinghook";
    static final String KEY_RESULT = "result";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        XposedBridge.log(TAG + ": loaded package " + lpparam.packageName
                + " process=" + lpparam.processName);

        Class<?> clazz;
        try {
            clazz = XposedHelpers.findClass(HOOK_CLASS, lpparam.classLoader);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": class not found " + HOOK_CLASS + " : " + t);
            return;
        }

        // 打一遍候选方法名，便于从 LSPosed 日志确认签名是否匹配
        for (Method m : clazz.getDeclaredMethods()) {
            if (m.getName().equals(HOOK_METHOD)) {
                XposedBridge.log(TAG + ": candidate " + m);
            }
        }

        try {
            XposedHelpers.findAndHookMethod(clazz, HOOK_METHOD, Object[].class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                harvest((Object[]) param.args[0]);
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": hook error: "
                                        + Log.getStackTraceString(t));
                            }
                        }
                    });
            XposedBridge.log(TAG + ": hooked " + HOOK_CLASS + "." + HOOK_METHOD + "(Object[])");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook failed: " + Log.getStackTraceString(t));
        }
    }

    /**
     * args 可能是：
     *   - Object[]，每个元素是 String（JSON）
     *   - Object[]，元素本身是 JSONObject/Map
     * 统一把每个元素 toString() 后当 JSON 解析。
     */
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
                    XposedBridge.log(TAG + ": decrypt failed: " + name);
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
        XposedBridge.log(TAG + ": captured " + captured + " node(s)");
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
        // 1) MODE_WORLD_READABLE 的 SharedPreferences：导出 App 用 XSharedPreferences 读
        try {
            Context ctx = (Context) XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentApplication");
            if (ctx != null) {
                SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE);
                sp.edit().putString(KEY_RESULT, json)
                        .putLong("updatedAt", System.currentTimeMillis())
                        .commit();
                XposedBridge.log(TAG + ": saved to prefs " + PREFS_NAME);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": prefs save failed: " + t);
        }

        // 2) 外部存储兜底
        String[] paths = {
                "/sdcard/Download/bitboo_pinghook.json",
                "/sdcard/bitboo_pinghook.json",
                "/data/local/tmp/bitboo_pinghook.json"
        };
        for (String p : paths) {
            try {
                java.io.FileOutputStream fos = new java.io.FileOutputStream(p);
                fos.write(json.getBytes("UTF-8"));
                fos.close();
                XposedBridge.log(TAG + ": wrote " + p);
                return;
            } catch (Throwable ignored) {
            }
        }
    }
}
