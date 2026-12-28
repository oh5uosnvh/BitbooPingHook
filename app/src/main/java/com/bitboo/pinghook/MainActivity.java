package com.bitboo.pinghook;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 读取 hook 落盘的结果并展示 + 一键启动 Bitboo。
 *
 * 读取顺序：
 *   1) 直接读（本 app 能读到的路径）
 *   2) 读不到就 su -c cat（设备有 root，LSPosed 用户都有）
 *
 * 界面：节点区（上）/ 明文区（下）/ 底部一个「复制当前区域」按钮。
 */
public class MainActivity extends Activity {

    private static final String[] RESULT_PATHS = {
            "/sdcard/Download/bitboo_pinghook.json",
            "/data/data/com.omer.bitboo/files/bitboo_pinghook.json",
            "/data/local/tmp/bitboo_pinghook.json"
    };

    private static final String[] LOG_PATHS = {
            "/sdcard/Download/bitboo_hook_debug.log",
            "/data/data/com.omer.bitboo/files/bitboo_hook_debug.log"
    };

    private TextView tvStatus;
    private TextView nodeArea;
    private TextView plainArea;
    private int activeArea = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.parseColor("#FF121212"));

        TextView title = new TextView(this);
        title.setText("BitbooPingHook");
        title.setTextSize(22);
        title.setTextColor(Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        tvStatus = new TextView(this);
        tvStatus.setTextSize(12);
        tvStatus.setTextColor(Color.parseColor("#FFB0B0B0"));
        tvStatus.setPadding(0, dp(6), 0, dp(6));
        root.addView(tvStatus);

        // 启动 Bitboo 按钮
        Button launch = new Button(this);
        launch.setText("启动 Bitboo");
        launch.setAllCaps(false);
        launch.setOnClickListener(v -> launchBitboo());
        root.addView(launch, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));

        TextView nodeLabel = new TextView(this);
        nodeLabel.setText("节点区（点一下选中）");
        nodeLabel.setTextColor(Color.parseColor("#FF9BD0FF"));
        nodeLabel.setTextSize(12);
        root.addView(nodeLabel);

        ScrollView svNode = new ScrollView(this);
        nodeArea = new TextView(this);
        nodeArea.setTextColor(Color.parseColor("#FFDDDDDD"));
        nodeArea.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        nodeArea.setTypeface(Typeface.MONOSPACE);
        nodeArea.setTextIsSelectable(true);
        svNode.addView(nodeArea);
        root.addView(svNode, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(150)));

        TextView plainLabel = new TextView(this);
        plainLabel.setText("明文区（点一下选中）");
        plainLabel.setTextColor(Color.parseColor("#FF9BD0FF"));
        plainLabel.setTextSize(12);
        root.addView(plainLabel);

        ScrollView svPlain = new ScrollView(this);
        plainArea = new TextView(this);
        plainArea.setTextColor(Color.parseColor("#FFDDDDDD"));
        plainArea.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        plainArea.setTypeface(Typeface.MONOSPACE);
        plainArea.setTextIsSelectable(true);
        svPlain.addView(plainArea);
        root.addView(svPlain, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        nodeArea.setOnClickListener(v -> activeArea = 0);
        plainArea.setOnClickListener(v -> activeArea = 1);

        Button copyBtn = new Button(this);
        copyBtn.setText("复制当前区域");
        copyBtn.setAllCaps(false);
        copyBtn.setOnClickListener(v -> {
            String text = activeArea == 0 ? nodeArea.getText().toString()
                    : plainArea.getText().toString();
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("bitboo", text));
            Toast.makeText(this, activeArea == 0 ? "已复制节点区" : "已复制明文区",
                    Toast.LENGTH_SHORT).show();
        });
        root.addView(copyBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)));

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
    }

    private void launchBitboo() {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage("com.omer.bitboo");
            if (i == null) {
                tvStatus.setText("找不到 Bitboo（com.omer.bitboo）");
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            tvStatus.setText("启动失败: " + t);
        }
    }

    private void load() {
        SharedPreferences sp = getSharedPreferences(ResultReceiver.PREFS, MODE_PRIVATE);
        String json = sp.getString("result", null);
        long helloAt = sp.getLong("helloAt", 0);
        long hookedAt = sp.getLong("hookedAt", 0);
        long resultAt = sp.getLong("resultAt", 0);
        String hookedInfo = sp.getString("hookedInfo", "");
        String log = sp.getString("log", "");

        StringBuilder st = new StringBuilder();
        st.append("hook加载: ").append(helloAt == 0 ? "未见" : time(helloAt)).append("  ");
        st.append("hook挂载: ").append(hookedAt == 0 ? "未见" : time(hookedAt));
        if (hookedAt != 0) st.append(" (").append(hookedInfo).append(")");
        st.append("\n");
        if (resultAt != 0) st.append("结果时间: ").append(time(resultAt)).append("\n");

        if (json == null) {
            // 试试文件兜底
            for (String p : RESULT_PATHS) {
                String s2 = readFileQuick(p);
                if (s2 != null && !s2.isEmpty()) {
                    json = s2;
                    st.append("来自文件: ").append(p).append("\n");
                    break;
                }
            }
        }
        if (json == null) {
            st.append("还没有抓到数据。\n"
                    + "1. LSPosed 启用本模块并勾选 com.omer.bitboo（也勾上「系统框架」）\n"
                    + "2. 点上面「启动 Bitboo」，在 Bitboo 里点一次节点的延迟测试\n"
                    + "3. 返回这里自动刷新\n");
            if (log != null && !log.isEmpty()) {
                st.append("\n--- hook 日志 ---\n").append(tail(log, 1200));
            } else {
                st.append("\n(没有收到任何 hook 事件)\n正在尝试 su 读取 hook 日志…");
            }
            tvStatus.setText(st.toString());
            nodeArea.setText("");
            plainArea.setText("");
            if (log == null || log.isEmpty()) {
                final String base = st.toString();
                new Thread(() -> {
                    String l = readFile("/data/data/com.omer.bitboo/files/bitboo_hook_debug.log");
                    if (l == null) l = readFile("/sdcard/Download/bitboo_hook_debug.log");
                    final String fl = l;
                    runOnUiThread(() -> {
                        if (fl != null && !fl.isEmpty()) {
                            tvStatus.setText(base + "\n--- su 读到的 hook 日志 ---\n" + tail(fl, 1200));
                        } else {
                            tvStatus.setText(base.replace("正在尝试 su 读取 hook 日志…",
                                    "(su 也读不到 hook 日志 → 模块没被加载进 Bitboo)"));
                        }
                    });
                }).start();
            }
            return;
        }

        try {
            JSONObject root = new JSONObject(json);
            JSONArray nodes = root.optJSONArray("nodes");
            int n = nodes == null ? 0 : nodes.length();
            st.append("节点数: ").append(n);
            tvStatus.setText(st.toString());

            StringBuilder nsb = new StringBuilder();
            StringBuilder psb = new StringBuilder();
            for (int i = 0; i < n; i++) {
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
            nodeArea.setText(nsb.toString());
            plainArea.setText(psb.toString());
        } catch (Throwable t) {
            tvStatus.setText("解析失败: " + t);
            nodeArea.setText(json);
            plainArea.setText("");
        }
    }

    private static String time(long ms) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm:ss");
        return f.format(new java.util.Date(ms));
    }

    /** 直接读，不调 su（避免主线程卡住） */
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

    private String readLog() {
        for (String p : LOG_PATHS) {
            String s = readFile(p);
            if (s != null && !s.isEmpty()) return s;
        }
        return null;
    }

    private static String tail(String s, int n) {
        if (s.length() <= n) return s;
        return s.substring(s.length() - n);
    }

    /** 先直接读，失败就 su -c cat */
    private String readFile(String path) {
        try {
            File f = new File(path);
            if (f.canRead() && f.length() > 0) {
                return new String(readAll(f), StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
        }
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "cat " + path});
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                p.destroy();
                return null;
            }
            InputStream in = p.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            in.close();
            String s = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            return s.isEmpty() ? null : s;
        } catch (Throwable ignored) {
            return null;
        }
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

    private int dp(int v) {
        return (int) (getResources().getDisplayMetrics().density * v);
    }
}
