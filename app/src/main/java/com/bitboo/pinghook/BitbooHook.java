package com.bitboo.pinghook;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import android.app.AndroidAppHelper;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed 入口：只做抓数据 + 落盘。
 *
 * 目标: com.omer.bitboo
 * 方法: 任意类里的 bitbooPingTcp(Object[])
 *       —— 日志显示真实实现在 android.graphics.GradPoosiep（混淆后挪到假包），
 *          MainActivity 只有 access$900 桥接。所以不能只 hook MainActivity。
 *
 * 找法（三层，任一层成功即 hook）:
 *   1) 已知类名直接找: com.omer.bitboo.MainActivity / android.graphics.GradPoosiep
 *   2) DexFile 扫描 APK 里所有类，逐个 loadClass 找 bitbooPingTcp
 *   3) hook ClassLoader.loadClass，之后加载的类也检查
 *
 * 落盘（全部 chmod 644）:
 *   /data/data/com.omer.bitboo/files/bitboo_pinghook.json   ← 本进程自己写，一定成功
 *   /sdcard/Download/bitboo_pinghook.json                   ← 可能被 scoped storage 挡
 *   /data/local/tmp/bitboo_pinghook.json                    ← 一般只有 shell 能写，失败正常
 * 应用侧读不到就 su -c cat。
 */
public class BitbooHook implements IXposedHookLoadPackage {

    static final String TAG = "BitbooPingHook";
    static final String TARGET_PKG = "com.omer.bitboo";
    static final String METHOD = "bitbooPingTcp";

    private static volatile Context appCtx;
    private static volatile ClassLoader appClassLoader;
    private static final Set<String> hookedClasses = new HashSet<>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        dlog("==== handleLoadPackage pkg=" + lpparam.packageName
                + " proc=" + lpparam.processName
                + " first=" + lpparam.isFirstApplication);

        try {
            appCtx = (Context) XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentApplication");
        } catch (Throwable t) {
            dlog("currentApplication failed " + t);
        }
        appClassLoader = lpparam.classLoader;
        scheduleHello();

        // 1) 已知类名
        tryHookByName("com.omer.bitboo.MainActivity");
        tryHookByName("android.graphics.GradPoosiep");

        // 2) DexFile 全量扫描
        try {
            scanDex();
        } catch (Throwable t) {
            dlog("scanDex failed " + t);
        }

        // 3) loadClass 兜底（延迟加载的类）
        try {
            XposedHelpers.findAndHookMethod(ClassLoader.class, "loadClass", String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!hookedClasses.isEmpty()) return;
                                Object r = param.getResult();
                                if (!(r instanceof Class)) return;
                                Class<?> c = (Class<?>) r;
                                if (c.getClassLoader() != appClassLoader) return;
                                String cn = c.getName();
                                if (cn.startsWith("java.") || cn.startsWith("androidx.")
                                        || cn.startsWith("kotlin.") || cn.startsWith("android.")) {
                                    return;
                                }
                                hookIfHasMethod(c);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            dlog("loadClass hook failed " + t);
        }
    }

    private static void tryHookByName(String className) {
        try {
            Class<?> c = XposedHelpers.findClass(className, appClassLoader);
            dlog("found class " + className);
            hookIfHasMethod(c);
        } catch (Throwable t) {
            dlog("class not found " + className + " : " + t);
        }
    }

    private static void hookIfHasMethod(Class<?> c) {
        if (c == null) return;
        String cn = c.getName();
        synchronized (hookedClasses) {
            if (hookedClasses.contains(cn)) return;
        }
        try {
            for (Method m : c.getDeclaredMethods()) {
                if (!METHOD.equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length != 1) continue;
                if (!pt[0].isArray() || pt[0].getComponentType() != Object.class) continue;

                synchronized (hookedClasses) {
                    if (hookedClasses.contains(cn)) return;
                    hookedClasses.add(cn);
                }
                try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object[] args = (Object[]) param.args[0];
                            int n = harvest(args);
                            dlog("ping captured=" + n + " from " + cn);
                        } catch (Throwable t) {
                            dlog("hook err " + Log.getStackTraceString(t));
                        }
                    }
                });
                dlog("HOOKED " + cn + "." + METHOD + "(Object[])");
                sendEvent("hooked", cn + "." + METHOD);
                return;
                } catch (Throwable t) {
                    synchronized (hookedClasses) { hookedClasses.remove(cn); }
                    dlog("hookMethod failed " + cn + " : " + t);
                }
            }
        } catch (Throwable t) {
            dlog("hookIfHasMethod " + cn + " err " + t);
        }
    }

    /** 扫 APK 里的所有类名，找声明了 bitbooPingTcp 的类 */
    private static void scanDex() {
        Context ctx = appCtx;
        if (ctx == null) {
            dlog("scanDex: appCtx null");
            return;
        }
        ApplicationInfo ai = ctx.getApplicationInfo();
        String[] apks = {ai.sourceDir, ai.publicSourceDir};
        for (String apk : apks) {
            if (apk == null) continue;
            try {
                dalvik.system.DexFile df = new dalvik.system.DexFile(new File(apk));
                java.util.Enumeration<String> en = df.entries();
                int total = 0, hit = 0;
                while (en.hasMoreElements()) {
                    String cn = en.nextElement();
                    total++;
                    try {
                        Class<?> c = Class.forName(cn, false, appClassLoader);
                        if (hasMethod(c)) {
                            hit++;
                            dlog("dex hit " + cn);
                            hookIfHasMethod(c);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                dlog("scanDex " + apk + " classes=" + total + " hits=" + hit);
            } catch (Throwable t) {
                dlog("DexFile " + apk + " failed: " + t);
            }
        }
    }

    private static boolean hasMethod(Class<?> c) {
        try {
            for (Method m : c.getDeclaredMethods()) {
                if (METHOD.equals(m.getName())) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ------------------------------------------------------------------ 抓数据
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
                        if (r.bitbooMode != null && !r.bitbooMode.isEmpty()) {
                            node.put("bitboo", r.bitbooMode);
                        }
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

        // 累计：把之前抓到的节点也带上（按 id/name 去重，新的覆盖旧的）
        JSONArray merged = mergeWithExisting(nodes);

        JSONObject root = new JSONObject();
        root.put("ts", System.currentTimeMillis());
        root.put("package", TARGET_PKG);
        root.put("count", merged.length());
        root.put("nodes", merged);

        String out = root.toString();
        save(out);
        sendEvent("result", out);
        return captured;
    }

    private static final String[] RESULT_FILES = {
            "/sdcard/Download/bitboo_pinghook.json",
            "/data/data/com.omer.bitboo/files/bitboo_pinghook.json",
            "/data/local/tmp/bitboo_pinghook.json"
    };

    /** 读旧结果 + 新结果合并（按 id，其次 name 去重；同 key 用新的覆盖） */
    private static JSONArray mergeWithExisting(JSONArray fresh) {
        Map<String, JSONObject> map = new LinkedHashMap<>();
        for (String p : RESULT_FILES) {
            try {
                File f = new File(p);
                if (!f.canRead() || f.length() == 0) continue;
                byte[] buf = new byte[(int) f.length()];
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                int off = 0, r;
                while (off < buf.length && (r = in.read(buf, off, buf.length - off)) > 0) off += r;
                in.close();
                JSONObject old = new JSONObject(new String(buf, 0, off, "UTF-8"));
                JSONArray arr = old.optJSONArray("nodes");
                if (arr == null) continue;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String k = key(o);
                    if (!map.containsKey(k)) map.put(k, o);
                }
                break;
            } catch (Throwable t) {
                dlog("merge read " + p + " failed " + t);
            }
        }
        for (int i = 0; i < fresh.length(); i++) {
            JSONObject o = fresh.optJSONObject(i);
            if (o == null) continue;
            map.put(key(o), o);
        }
        JSONArray out = new JSONArray();
        for (JSONObject o : map.values()) out.put(o);
        return out;
    }

    private static String key(JSONObject o) {
        String id = o.optString("id", "");
        if (!id.isEmpty()) return "id:" + id;
        return "name:" + o.optString("name", "");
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
                "/data/data/com.omer.bitboo/files/bitboo_pinghook.json",
                "/sdcard/Download/bitboo_pinghook.json",
                "/data/local/tmp/bitboo_pinghook.json"
        };
        for (String p : paths) {
            try {
                File f = new File(p);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(data);
                fos.close();
                dlog("wrote " + p + " (" + data.length + "B)");
                // 尝试 chmod 644 让别的 uid 能读（可能失败，应用侧会 su 兜底）
                try {
                    Runtime.getRuntime().exec(new String[]{"chmod", "644", p}).waitFor();
                } catch (Throwable ignored) {
                }
            } catch (Throwable e) {
                dlog("write " + p + " failed: " + e);
            }
        }
    }


    /** 拿 Bitboo 的 Application Context；handleLoadPackage 阶段可能还没建好，多重兜底 */
    private static Context getCtx() {
        Context c = appCtx;
        if (c != null) return c;
        try {
            c = AndroidAppHelper.currentApplication();
        } catch (Throwable ignored) {
        }
        if (c == null) {
            try {
                Object at = XposedHelpers.callStaticMethod(
                        XposedHelpers.findClass("android.app.ActivityThread", null),
                        "currentActivityThread");
                if (at != null) c = (Context) XposedHelpers.callMethod(at, "getApplication");
            } catch (Throwable ignored) {
            }
        }
        if (c != null) appCtx = c;
        return c;
    }

    private static final List<String[]> PENDING = new ArrayList<>();

    /** 通过显式广播把事件发给模块 App（不依赖文件权限） */
    private static void sendEvent(String type, String payload) {
        try {
            Context ctx = getCtx();
            if (ctx == null) {
                synchronized (PENDING) {
                    if (PENDING.size() < 60) PENDING.add(new String[]{type, payload});
                }
                return;
            }
            Intent i = new Intent("com.bitboo.pinghook.EVENT");
            i.setClassName("com.bitboo.pinghook", "com.bitboo.pinghook.ResultReceiver");
            i.putExtra("type", type);
            i.putExtra("payload", payload == null ? "" : payload);
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            ctx.sendBroadcast(i);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": sendEvent " + type + " failed: " + t);
        }
    }

    /** 后台重试：等 Context 可用后补发 hello（handleLoadPackage 阶段常常拿不到） */
    private static void scheduleHello() {
        Thread t = new Thread(() -> {
            for (int i = 0; i < 120; i++) {
                Context c = getCtx();
                if (c != null) {
                    dlog("ctx ready after " + i + " tries");
                    sendEvent("hello", "pkg=" + TARGET_PKG + " proc=" + c.getPackageName());
                    List<String[]> copy;
                    synchronized (PENDING) {
                        copy = new ArrayList<>(PENDING);
                        PENDING.clear();
                    }
                    for (String[] e : copy) sendEvent(e[0], e[1]);
                    return;
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                }
            }
            dlog("ctx never ready");
        }, "bitboo-hello");
        t.setDaemon(true);
        t.start();
    }

    private static void dlog(String msg) {
        XposedBridge.log(TAG + ": " + msg);
        try { sendEvent("log", msg); } catch (Throwable ignored) {}
        String line = System.currentTimeMillis() + " " + msg + "\n";
        String[] paths = {
                "/data/data/com.omer.bitboo/files/bitboo_hook_debug.log",
                "/sdcard/Download/bitboo_hook_debug.log"
        };
        for (String p : paths) {
            try {
                File f = new File(p);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileOutputStream fos = new FileOutputStream(f, true);
                fos.write(line.getBytes("UTF-8"));
                fos.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
