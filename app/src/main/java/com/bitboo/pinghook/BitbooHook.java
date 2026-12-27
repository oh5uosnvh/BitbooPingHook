package com.bitboo.pinghook;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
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
 * LSPosed / Xposed 入口 —— 悬浮窗版。
 *
 * 目标包: com.omer.bitboo
 * 类:    com.omer.bitboo.MainActivity
 * 方法:  bitbooPingTcp(Object[])     // 点节点“延迟测试/Ping”时调用
 *
 * 行为：
 *   - hook 加载后，在 Bitboo 进程里 addView 一个悬浮图标（需要悬浮窗权限）
 *   - 每次触发 ping，抓 args → AES 解密 → 转 share link + Clash，写内存 + prefs + 文件
 *   - 悬浮图标上显示已抓到的节点数；点击图标弹出内容，带「复制全部」「复制分享链接」「复制 Clash」按钮
 *   - 图标可拖动
 */
public class BitbooHook implements IXposedHookLoadPackage {

    static final String TAG = "BitbooPingHook";
    static final String TARGET_PKG = "com.omer.bitboo";
    static final String HOOK_CLASS = "com.omer.bitboo.MainActivity";
    static final String HOOK_METHOD = "bitbooPingTcp";
    static final String PREFS_NAME = "bitboo_pinghook";
    static final String KEY_RESULT = "result";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // 进程内共享状态
    private static String lastJson;          // 完整结果 JSON
    private static int lastCount = 0;
    private static boolean overlayAdded = false;
    private static WindowManager wm;
    private static TextView ballView;
    private static View panelView;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        XposedBridge.log(TAG + ": loaded pkg " + lpparam.packageName + " proc=" + lpparam.processName);

        final Class<?> clazz;
        try {
            clazz = XposedHelpers.findClass(HOOK_CLASS, lpparam.classLoader);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": class not found: " + t);
            return;
        }

        for (Method m : clazz.getDeclaredMethods()) {
            if (m.getName().equals(HOOK_METHOD)) XposedBridge.log(TAG + ": candidate " + m);
        }

        // 1) hook 目标方法
        try {
            XposedHelpers.findAndHookMethod(clazz, HOOK_METHOD, Object[].class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object[] args = (Object[]) param.args[0];
                                int n = harvest(args);
                                if (n > 0) {
                                    lastCount = n;
                                    updateBall();
                                    MAIN.post(() -> {
                                        if (panelView != null && panelView.getVisibility() == View.VISIBLE) {
                                            refreshPanel();
                                        }
                                    });
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": hook err " + Log.getStackTraceString(t));
                            }
                        }
                    });
            XposedBridge.log(TAG + ": hooked " + HOOK_CLASS + "." + HOOK_METHOD + "(Object[])");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook failed " + Log.getStackTraceString(t));
        }

        // 2) 延迟一点，在 Activity 起来后再加悬浮窗
        MAIN.postDelayed(BitbooHook::ensureOverlay, 1200);
    }

    // ------------------------------------------------------------------ 抓取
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
        try {
            Context ctx = getAppContext();
            if (ctx != null) {
                SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE);
                sp.edit().putString(KEY_RESULT, json)
                        .putLong("updatedAt", System.currentTimeMillis())
                        .commit();
                XposedBridge.log(TAG + ": saved prefs");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": prefs save fail " + t);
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
                XposedBridge.log(TAG + ": wrote " + p);
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    static Context getAppContext() {
        try {
            Object o = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentApplication");
            if (o instanceof Context) return (Context) o;
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ 悬浮窗
    private static void ensureOverlay() {
        if (overlayAdded) return;
        Context ctx = getAppContext();
        if (ctx == null) {
            MAIN.postDelayed(BitbooHook::ensureOverlay, 800);
            return;
        }
        try {
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;

            ballView = new TextView(ctx);
            ballView.setText("0");
            ballView.setTextColor(Color.WHITE);
            ballView.setTextSize(14);
            ballView.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(Color.parseColor("#E6007AFF"));
            ballView.setBackground(bg);
            ballView.setPadding(10, 10, 10, 10);

            int size = dp(ctx, 48);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    size, size,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.END;
            lp.x = dp(ctx, 12);
            lp.y = dp(ctx, 220);
            wm.addView(ballView, lp);
            overlayAdded = true;

            attachDrag(ballView, lp, ctx);
            ballView.setOnClickListener(v -> togglePanel(ctx));
            XposedBridge.log(TAG + ": overlay added");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": overlay add failed " + t);
        }
    }

    private static void attachDrag(View v, WindowManager.LayoutParams lp, Context ctx) {
        v.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy;
            boolean moved;

            @Override
            public boolean onTouch(View view, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        dx = e.getRawX() - lp.x;
                        dy = e.getRawY() - lp.y;
                        moved = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = (int) (e.getRawX() - dx);
                        lp.y = (int) (e.getRawY() - dy);
                        if (Math.abs(e.getRawX() - dx) > 4 || Math.abs(e.getRawY() - dy) > 4) moved = true;
                        try { wm.updateViewLayout(view, lp); } catch (Throwable ignored) {}
                        return moved;
                }
                return false;
            }
        });
    }

    private static void updateBall() {
        MAIN.post(() -> {
            if (ballView != null) ballView.setText(String.valueOf(lastCount));
        });
    }

    private static void togglePanel(Context ctx) {
        if (panelView != null) {
            try { wm.removeView(panelView); } catch (Throwable ignored) {}
            panelView = null;
            return;
        }
        panelView = buildPanel(ctx);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                dp(ctx, 460),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        try {
            wm.addView(panelView, lp);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": panel add fail " + t);
            panelView = null;
        }
    }

    private static View buildPanel(Context ctx) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F21B1B1B"));
        int pad = dp(ctx, 12);
        root.setPadding(pad, pad, pad, pad);

        TextView bar = new TextView(ctx);
        bar.setText("BitbooPingHook  点击×关闭");
        bar.setTextColor(Color.WHITE);
        bar.setTextSize(15);
        bar.setOnClickListener(v -> togglePanel(ctx));
        root.addView(bar);

        ScrollView sv = new ScrollView(ctx);
        TextView content = new TextView(ctx);
        content.setTextColor(Color.parseColor("#DDFFFFFF"));
        content.setTextSize(11);
        content.setTypeface(android.graphics.Typeface.MONOSPACE);
        content.setTextIsSelectable(true);
        content.setId(android.R.id.text1);
        sv.addView(content);
        root.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 300)));

        LinearLayout btns = new LinearLayout(ctx);
        btns.setOrientation(LinearLayout.HORIZONTAL);

        Button b1 = makeBtn(ctx, "复制全部");
        Button b2 = makeBtn(ctx, "复制链接");
        Button b3 = makeBtn(ctx, "复制Clash");
        btns.addView(b1);
        btns.addView(b2);
        btns.addView(b3);
        root.addView(btns);

        b1.setOnClickListener(v -> {
            copy(ctx, buildAllText(), "已复制全部");
        });
        b2.setOnClickListener(v -> {
            copy(ctx, buildShares(), "已复制分享链接");
        });
        b3.setOnClickListener(v -> {
            copy(ctx, buildClash(), "已复制 Clash 配置");
        });

        root.setTag(R.id.panel_content, content);
        content.setText(buildAllText());
        return root;
    }

    private static void refreshPanel() {
        if (panelView == null) return;
        View c = panelView.findViewWithTag(R.id.panel_content);
        if (c instanceof TextView) ((TextView) c).setText(buildAllText());
    }

    private static Button makeBtn(Context ctx, String text) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextSize(12);
        b.setAllCaps(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, 46), 1f);
        lp.setMargins(3, 0, 3, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private static void copy(Context ctx, String text, String msg) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("bitboo", text));
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
    }

    private static String buildAllText() {
        if (lastJson == null) return "还没有抓到数据\n→ 在 Bitboo 里点一次节点的延迟测试/Ping";
        try {
            JSONObject root = new JSONObject(lastJson);
            JSONArray nodes = root.optJSONArray("nodes");
            StringBuilder sb = new StringBuilder();
            sb.append("共 ").append(nodes.length()).append(" 个节点\n\n");
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject o = nodes.getJSONObject(i);
                sb.append(i + 1).append(". ").append(o.optString("name"));
                sb.append(" [").append(o.optString("proto", "?")).append("]");
                String err = o.optString("error", "");
                if (!err.isEmpty()) sb.append(" <").append(err).append(">");
                sb.append("\n");
                String share = o.optString("share", "");
                if (!share.isEmpty()) sb.append("   ").append(share).append("\n");
                sb.append("   明文: ").append(o.optString("plain", "")).append("\n\n");
            }
            return sb.toString();
        } catch (Throwable t) {
            return lastJson;
        }
    }

    private static String buildShares() {
        if (lastJson == null) return "";
        try {
            JSONArray nodes = new JSONObject(lastJson).optJSONArray("nodes");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < nodes.length(); i++) {
                String s = nodes.getJSONObject(i).optString("share", "");
                if (!s.isEmpty()) sb.append(s).append("\n");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String buildClash() {
        if (lastJson == null) return "";
        try {
            JSONArray nodes = new JSONObject(lastJson).optJSONArray("nodes");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject c = nodes.getJSONObject(i).optJSONObject("clash");
                if (c != null) sb.append(c.toString()).append("\n");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static int dp(Context ctx, int v) {
        return (int) (ctx.getResources().getDisplayMetrics().density * v);
    }
}
