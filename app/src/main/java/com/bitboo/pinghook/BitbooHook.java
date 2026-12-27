package com.bitboo.pinghook;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed 入口 —— 悬浮球跟着 Bitboo 走（挂在 Bitboo 进程里）。
 *
 * 目标: com.omer.bitboo / com.omer.bitboo.MainActivity / bitbooPingTcp(Object[])
 *
 * 权限：TYPE_APPLICATION_OVERLAY 看的是「创建 WindowManager 的 Context」的 uid。
 * 这里用 createPackageContext("com.bitboo.pinghook") 拿模块 Context，
 * 再从它取 WINDOW_SERVICE —— 判的是模块自己的 SYSTEM_ALERT_WINDOW 权限。
 *
 * 面板：上半「节点区」（share link），下半「明文区」（解密后的 JSON）。
 * 底部一个「复制当前区域」按钮，复制你点选/查看的那一区。
 */
public class BitbooHook implements IXposedHookLoadPackage {

    static final String TAG = "BitbooPingHook";
    static final String TARGET_PKG = "com.omer.bitboo";
    static final String MODULE_PKG = "com.bitboo.pinghook";
    static final String HOOK_CLASS = "com.omer.bitboo.MainActivity";
    static final String HOOK_METHOD = "bitbooPingTcp";

    private static volatile Context bitbooApp;
    private static volatile Context moduleCtx;
    private static volatile WindowManager wm;
    private static volatile TextView ball;
    private static volatile View panel;
    private static volatile int count = 0;
    private static volatile String lastJson;
    private static volatile int activeArea = 0; // 0=节点区 1=明文区

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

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
            bitbooApp = (Context) XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentApplication");
        } catch (Throwable t) {
            dlog("currentApplication failed " + t);
        }

        for (Method m : clazz.getDeclaredMethods()) {
            if (m.getName().equals(HOOK_METHOD)) dlog("candidate " + m);
        }

        // hook 目标方法
        try {
            XposedHelpers.findAndHookMethod(clazz, HOOK_METHOD, Object[].class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object[] args = (Object[]) param.args[0];
                                int n = harvest(args);
                                dlog("ping captured=" + n);
                                if (n > 0) {
                                    count = n;
                                    MAIN.post(() -> {
                                        refreshBall();
                                        if (panel != null) refreshPanel();
                                    });
                                }
                            } catch (Throwable t) {
                                dlog("hook err " + Log.getStackTraceString(t));
                            }
                        }
                    });
            dlog("hooked " + HOOK_CLASS + "." + HOOK_METHOD);
        } catch (Throwable t) {
            dlog("hook failed " + Log.getStackTraceString(t));
        }

        // 何时挂球：handleResumeActivity 之后（主线程、Activity token 就绪）
        try {
            Class<?> at = XposedHelpers.findClass("android.app.ActivityThread", null);
            int hooked = 0;
            for (Method m : at.getDeclaredMethods()) {
                if (!"handleResumeActivity".equals(m.getName())) continue;
                try {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Context c = (Context) XposedHelpers.callMethod(param.thisObject, "getApplication");
                                if (c == null) c = bitbooApp;
                                if (c != null && TARGET_PKG.equals(c.getPackageName())) {
                                    MAIN.post(BitbooHook::ensureBall);
                                }
                            } catch (Throwable t) {
                                dlog("resume inner err " + t);
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable t) {
                    dlog("hook " + m + " failed " + t);
                }
            }
            dlog("resume hooks=" + hooked);
        } catch (Throwable t) {
            dlog("activitythread hook failed " + Log.getStackTraceString(t));
        }

        MAIN.postDelayed(BitbooHook::poll, 1000);
    }

    private static void poll() {
        try {
            if (ball == null) ensureBall();
        } catch (Throwable t) {
            dlog("poll err " + t);
        }
        if (ball == null) MAIN.postDelayed(BitbooHook::poll, 1000);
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

        lastJson = root.toString();
        save(lastJson);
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
        try {
            Context ctx = bitbooApp;
            if (ctx != null) {
                java.io.File dir = new java.io.File("/data/data/com.omer.bitboo/shared_prefs");
                if (dir.exists() || dir.mkdirs()) {
                    java.io.File f = new java.io.File(dir, "bitboo_pinghook.xml");
                    String xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
                            + "<string name=\"result\">" + esc(json) + "</string>\n"
                            + "<long name=\"updatedAt\" value=\"" + System.currentTimeMillis() + "\"/>\n</map>\n";
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
                    fos.write(xml.getBytes("UTF-8"));
                    fos.close();
                    try { Runtime.getRuntime().exec(new String[]{"chmod", "644", f.getAbsolutePath()}).waitFor(); } catch (Throwable ignored) {}
                    try { Runtime.getRuntime().exec(new String[]{"chmod", "755", dir.getAbsolutePath()}).waitFor(); } catch (Throwable ignored) {}
                    written = true;
                }
            }
        } catch (Throwable t) {
            dlog("prefs xml fail " + t);
        }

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
                written = true;
                break;
            } catch (Throwable e) {
                dlog("write " + p + " failed " + e);
            }
        }
        if (!written) dlog("NO OUTPUT PATH WRITABLE");
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    // ------------------------------------------------------------------ 球 + 面板
    private static Context overlayCtx() {
        if (moduleCtx != null) return moduleCtx;
        try {
            if (bitbooApp != null) {
                moduleCtx = bitbooApp.createPackageContext(MODULE_PKG, 0);
                dlog("moduleCtx ok");
                return moduleCtx;
            }
        } catch (Throwable t) {
            dlog("createPackageContext failed " + t);
        }
        return null;
    }

    private static void ensureBall() {
        if (ball != null) return;
        Context ctx = overlayCtx();
        if (ctx == null) {
            dlog("overlayCtx null");
            return;
        }
        try {
            if (!canDraw(ctx)) {
                dlog("no overlay permission for module");
                return;
            }
            if (wm == null) {
                wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            }
            if (wm == null) {
                dlog("wm null");
                return;
            }

            TextView b = new TextView(ctx);
            b.setText(String.valueOf(count));
            b.setTextColor(Color.WHITE);
            b.setTextSize(14);
            b.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(Color.parseColor("#E6007AFF"));
            b.setBackground(bg);

            int size = dp(ctx, 48);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    size, size,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.END;
            lp.x = dp(ctx, 12);
            lp.y = dp(ctx, 200);

            wm.addView(b, lp);
            ball = b;
            dlog("ball added");
            drag(b, lp);
            b.setOnClickListener(v -> togglePanel(ctx));
        } catch (Throwable t) {
            dlog("ensureBall fail " + Log.getStackTraceString(t));
        }
    }

    private static boolean canDraw(Context ctx) {
        try {
            Class<?> s = XposedHelpers.findClass("android.provider.Settings", null);
            Object r = XposedHelpers.callStaticMethod(s, "canDrawOverlays", ctx);
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            dlog("canDrawOverlays err " + t);
            return false;
        }
    }

    private static void drag(View v, WindowManager.LayoutParams lp) {
        v.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, startX, startY;
            boolean moved;

            @Override
            public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startX = lp.x;
                        startY = lp.y;
                        moved = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (Math.abs(dx) > 6 || Math.abs(dy) > 6) moved = true;
                        if (moved) {
                            lp.x = (int) (startX - dx);
                            lp.y = (int) (startY + dy);
                            try { wm.updateViewLayout(view, lp); } catch (Throwable ignored) {}
                        }
                        return moved;
                    case MotionEvent.ACTION_UP:
                        return moved;
                }
                return false;
            }
        });
    }

    private static void refreshBall() {
        if (ball != null) ball.setText(String.valueOf(count));
    }

    private static void togglePanel(Context ctx) {
        if (panel != null) {
            try { wm.removeView(panel); } catch (Throwable ignored) {}
            panel = null;
            return;
        }
        panel = buildPanel(ctx);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(ctx, 520),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        try {
            wm.addView(panel, lp);
        } catch (Throwable t) {
            dlog("panel add fail " + Log.getStackTraceString(t));
            panel = null;
        }
    }

    private static View buildPanel(Context ctx) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F21B1B1B"));
        int pad = dp(ctx, 12);
        root.setPadding(pad, pad, pad, pad);

        TextView bar = new TextView(ctx);
        bar.setText("BitbooPingHook   点此关闭");
        bar.setTextColor(Color.WHITE);
        bar.setTextSize(15);
        bar.setOnClickListener(v -> togglePanel(ctx));
        root.addView(bar);

        TextView nodeTitle = new TextView(ctx);
        nodeTitle.setText("节点区（点一下选中）");
        nodeTitle.setTextColor(Color.parseColor("#FF9BD0FF"));
        nodeTitle.setTextSize(12);
        root.addView(nodeTitle);

        ScrollView svNode = new ScrollView(ctx);
        TextView nodeText = new TextView(ctx);
        nodeText.setTextColor(Color.parseColor("#DDFFFFFF"));
        nodeText.setTextSize(11);
        nodeText.setTypeface(Typeface.MONOSPACE);
        nodeText.setTextIsSelectable(true);
        nodeText.setTag("area_nodes");
        svNode.addView(nodeText);
        root.addView(svNode, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 170)));

        TextView plainTitle = new TextView(ctx);
        plainTitle.setText("明文区（点一下选中）");
        plainTitle.setTextColor(Color.parseColor("#FF9BD0FF"));
        plainTitle.setTextSize(12);
        root.addView(plainTitle);

        ScrollView svPlain = new ScrollView(ctx);
        TextView plainText = new TextView(ctx);
        plainText.setTextColor(Color.parseColor("#DDFFFFFF"));
        plainText.setTextSize(11);
        plainText.setTypeface(Typeface.MONOSPACE);
        plainText.setTextIsSelectable(true);
        plainText.setTag("area_plain");
        svPlain.addView(plainText);
        root.addView(svPlain, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        nodeText.setOnClickListener(v -> activeArea = 0);
        plainText.setOnClickListener(v -> activeArea = 1);

        Button copyBtn = new Button(ctx);
        copyBtn.setText("复制当前区域");
        copyBtn.setAllCaps(false);
        copyBtn.setOnClickListener(v -> {
            String text = activeArea == 0 ? nodeAreaText() : plainAreaText();
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("bitboo", text));
            Toast.makeText(ctx, activeArea == 0 ? "已复制节点区" : "已复制明文区", Toast.LENGTH_SHORT).show();
        });
        root.addView(copyBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 46)));

        nodeText.setText(nodeAreaText());
        plainText.setText(plainAreaText());
        return root;
    }

    private static void refreshPanel() {
        if (panel == null) return;
        View n = panel.findViewWithTag("area_nodes");
        View p = panel.findViewWithTag("area_plain");
        if (n instanceof TextView) ((TextView) n).setText(nodeAreaText());
        if (p instanceof TextView) ((TextView) p).setText(plainAreaText());
    }

    private static String nodeAreaText() {
        if (lastJson == null) return "(还没有抓到节点)\n去 Bitboo 点一次节点延迟测试";
        try {
            JSONArray nodes = new JSONObject(lastJson).optJSONArray("nodes");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject o = nodes.getJSONObject(i);
                sb.append(o.optString("name")).append(" [").append(o.optString("proto", "?")).append("]\n");
                String share = o.optString("share", "");
                if (!share.isEmpty()) sb.append(share).append("\n");
                String err = o.optString("error", "");
                if (!err.isEmpty()) sb.append("  error: ").append(err).append("\n");
                sb.append("\n");
            }
            return sb.toString();
        } catch (Throwable t) {
            return lastJson;
        }
    }

    private static String plainAreaText() {
        if (lastJson == null) return "(还没有抓到明文)";
        try {
            JSONArray nodes = new JSONObject(lastJson).optJSONArray("nodes");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < nodes.length(); i++) {
                sb.append(nodes.getJSONObject(i).optString("plain", "")).append("\n");
            }
            return sb.toString();
        } catch (Throwable t) {
            return lastJson;
        }
    }

    private static int dp(Context ctx, int v) {
        return (int) (ctx.getResources().getDisplayMetrics().density * v);
    }

    private static void dlog(String msg) {
        XposedBridge.log(TAG + ": " + msg);
        try {
            java.io.FileOutputStream fos = new java.io.FileOutputStream(
                    "/sdcard/Download/bitboo_hook_debug.log", true);
            fos.write((System.currentTimeMillis() + " " + msg + "\n").getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {
        }
    }
}
