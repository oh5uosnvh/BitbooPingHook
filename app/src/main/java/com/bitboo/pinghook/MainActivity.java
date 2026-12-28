package com.bitboo.pinghook;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 界面：
 *   标题
 *   挂载时间 / 节点数
 *   节点区   [复制]
 *   ┌──────────────┐
 *   │ 节点内容      │
 *   └──────────────┘
 *   明文区   [复制]
 *   ┌──────────────┐
 *   │ 明文内容      │
 *   └──────────────┘
 *   [重置Bitboo] [启动Bitboo]
 */
public class MainActivity extends Activity {

    private static final String TARGET_PKG = "com.omer.bitboo";

    private static final String[] RESULT_PATHS = {
            "/sdcard/Download/bitboo_pinghook.json",
            "/data/data/com.omer.bitboo/files/bitboo_pinghook.json",
            "/data/local/tmp/bitboo_pinghook.json"
    };

    private TextView tvStatus;
    private TextView nodeArea;
    private TextView plainArea;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.parseColor("#FF121212"));
        root.setFitsSystemWindows(true);

        // 标题行：左边标题，右边红色垃圾桶（清空全部信息）
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("BitbooPingHook");
        title.setTextSize(22);
        title.setTextColor(Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ImageView trash = new ImageView(this);
        trash.setImageResource(R.drawable.ic_trash_red);
        trash.setPadding(dp(10), dp(4), dp(2), dp(4));
        trash.setOnClickListener(v -> clearAll());
        titleRow.addView(trash, new LinearLayout.LayoutParams(
                dp(40), dp(40)));

        root.addView(titleRow);

        tvStatus = new TextView(this);
        tvStatus.setTextSize(12);
        tvStatus.setTextColor(Color.parseColor("#FFB0B0B0"));
        tvStatus.setPadding(0, dp(6), 0, dp(10));
        root.addView(tvStatus);

        // ---- 节点区 ----
        root.addView(sectionHeader("节点区", () -> copy(nodeArea, "节点区")));
        nodeArea = makeArea();
        root.addView(frame(nodeArea), weightParams(1));

        // ---- 明文区 ----
        root.addView(sectionHeader("明文区", () -> copy(plainArea, "明文区")));
        plainArea = makeArea();
        root.addView(frame(plainArea), weightParams(1));

        // ---- 底部按钮 ----
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        rowLp.topMargin = dp(12);
        btns.setLayoutParams(rowLp);

        Button reset = new Button(this);
        reset.setText("重置Bitboo");
        reset.setAllCaps(false);
        reset.setOnClickListener(v -> resetBitboo());

        Button launch = new Button(this);
        launch.setText("启动Bitboo");
        launch.setAllCaps(false);
        launch.setOnClickListener(v -> launchBitboo());

        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        half.setMargins(dp(4), 0, dp(4), 0);
        btns.addView(reset, half);
        btns.addView(launch, half);

        root.addView(btns);

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
    }

    // ------------------------------------------------------------------ UI 构建
    private View sectionHeader(String label, Runnable onCopy) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        lp.topMargin = dp(4);
        row.setLayoutParams(lp);

        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.parseColor("#FF9BD0FF"));
        t.setTextSize(14);
        row.addView(t, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button b = new Button(this);
        b.setText("复制");
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setTextColor(Color.parseColor("#FF9BD0FF"));
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setOnClickListener(v -> onCopy.run());
        row.addView(b, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)));
        return row;
    }

    private TextView makeArea() {
        TextView tv = new TextView(this);
        tv.setTextColor(Color.parseColor("#FFDDDDDD"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(2), dp(2), dp(2), dp(2));
        return tv;
    }

    private View frame(TextView content) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#FF1B1B1B"));
        bg.setStroke(dp(1), Color.parseColor("#FFE6E6E6"));
        bg.setCornerRadius(dp(14));
        box.setBackground(bg);
        box.setPadding(dp(10), dp(8), dp(10), dp(8));

        ScrollView sv = new ScrollView(this);
        sv.addView(content);
        box.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT));
        return box;
    }

    private LinearLayout.LayoutParams weightParams(float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, w);
        lp.bottomMargin = dp(6);
        return lp;
    }

    private void copy(TextView tv, String what) {
        String text = tv == null ? "" : tv.getText().toString();
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("bitboo", text));
        Toast.makeText(this, "已复制" + what, Toast.LENGTH_SHORT).show();
    }

    /** 顶部红色垃圾桶：清空所有抓到的信息（事件 prefs + hook 的结果文件 + 界面） */
    private void clearAll() {
        try {
            getSharedPreferences(ResultReceiver.PREFS, MODE_PRIVATE).edit().clear().apply();
        } catch (Throwable ignored) {
        }
        nodeArea.setText("");
        plainArea.setText("");
        tvStatus.setText("未挂载");

        // hook 的累计结果文件也要删掉（否则下次 ping 又会合并回来）—— 用 root 删
        new Thread(() -> {
            StringBuilder cmd = new StringBuilder("rm -f");
            for (String p : RESULT_PATHS) cmd.append(' ').append(p);
            cmd.append(" /data/data/com.omer.bitboo/files/bitboo_pinghook.json");
            try {
                Process pr = Runtime.getRuntime().exec(
                        new String[]{"su", "-c", cmd.toString()});
                pr.waitFor(3, TimeUnit.SECONDS);
            } catch (Throwable ignored) {
            }
            runOnUiThread(() -> Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show());
        }).start();
    }

    // ------------------------------------------------------------------ 数据
    private void load() {
        SharedPreferences sp = getSharedPreferences(ResultReceiver.PREFS, MODE_PRIVATE);
        String json = sp.getString("result", null);
        long hookedAt = sp.getLong("hookedAt", 0);
        long helloAt = sp.getLong("helloAt", 0);

        if (json == null) {
            for (String p : RESULT_PATHS) {
                String s = readFileQuick(p);
                if (s != null && !s.isEmpty()) {
                    json = s;
                    break;
                }
            }
        }

        int n = 0;
        if (json != null) {
            try {
                JSONArray nodes = new JSONObject(json).optJSONArray("nodes");
                n = nodes == null ? 0 : nodes.length();
            } catch (Throwable ignored) {
            }
        }

        if (hookedAt == 0) {
            tvStatus.setText(helloAt == 0 ? "未挂载" : "未挂载（hook已加载，等待触发）");
        } else {
            tvStatus.setText("挂载时间: " + time(hookedAt) + "    节点数: " + n);
        }

        if (json == null) {
            nodeArea.setText("");
            plainArea.setText("");
            return;
        }
        try {
            JSONArray nodes = new JSONObject(json).optJSONArray("nodes");
            StringBuilder nsb = new StringBuilder();
            StringBuilder psb = new StringBuilder();
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject o = nodes.getJSONObject(i);
                nsb.append(o.optString("name")).append(" [")
                        .append(o.optString("proto", "?")).append("]\n");
                String share = o.optString("share", "");
                if (!share.isEmpty()) nsb.append(share).append("\n");
                String err = o.optString("error", "");
                if (!err.isEmpty()) nsb.append("  error: ").append(err).append("\n");
                nsb.append("\n");

                psb.append(o.optString("name")).append("\n")
                        .append(o.optString("plain", "")).append("\n\n");
            }
            nodeArea.setText(nsb.toString().trim());
            plainArea.setText(psb.toString().trim());
        } catch (Throwable t) {
            nodeArea.setText(json);
            plainArea.setText("");
        }
    }

    private static String time(long ms) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm:ss");
        return f.format(new java.util.Date(ms));
    }

    private String readFileQuick(String path) {
        try {
            File f = new File(path);
            if (f.canRead() && f.length() > 0) {
                return new String(readAll(f), StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
        in.close();
        return bos.toByteArray();
    }

    // ------------------------------------------------------------------ 按钮动作
    private void launchBitboo() {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(TARGET_PKG);
            if (i == null) {
                Toast.makeText(this, "找不到 Bitboo", Toast.LENGTH_SHORT).show();
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "启动失败: " + t, Toast.LENGTH_SHORT).show();
        }
    }

    /** 清空 Bitboo 数据：有 root 用 pm clear，没有就跳系统应用信息页让用户手动清 */
    private void resetBitboo() {
        tvStatus.setText("正在重置 Bitboo…");
        new Thread(() -> {
            String result = null;
            try {
                Process p = Runtime.getRuntime().exec(
                        new String[]{"su", "-c", "pm clear " + TARGET_PKG});
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                java.io.InputStream in = p.getInputStream();
                byte[] buf = new byte[512];
                int r;
                long end = System.currentTimeMillis() + 5000;
                while (System.currentTimeMillis() < end && (r = in.read(buf)) > 0) {
                    bos.write(buf, 0, r);
                }
                in.close();
                p.waitFor(2, TimeUnit.SECONDS);
                result = new String(bos.toByteArray(), StandardCharsets.UTF_8).trim();
            } catch (Throwable ignored) {
            }
            final String res = result;
            runOnUiThread(() -> {
                if (res != null && res.contains("Success")) {
                    Toast.makeText(this, "Bitboo 数据已清空", Toast.LENGTH_SHORT).show();
                    tvStatus.setText("Bitboo 已重置，请重新打开登录");
                } else {
                    Toast.makeText(this, "无 root 权限，跳转系统应用信息页", Toast.LENGTH_LONG).show();
                    try {
                        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + TARGET_PKG));
                        startActivity(i);
                    } catch (Throwable t) {
                        Toast.makeText(this, "跳转失败: " + t, Toast.LENGTH_SHORT).show();
                    }
                }
                load();
            });
        }).start();
    }

    private int dp(int v) {
        return (int) (getResources().getDisplayMetrics().density * v);
    }
}
