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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 界面：
 *   标题 + [复制] [垃圾桶]
 *   挂载时间 / 节点数
 *   [节点区] [明文区] [D系列] [R系列]   ← 胶囊切换
 *   ┌──────────────────────────────┐
 *   │ 当前选中项的内容              │
 *   └──────────────────────────────┘
 *   [重置Bitboo] [启动Bitboo]
 */
public class MainActivity extends Activity {

    private static final String TARGET_PKG = "com.omer.bitboo";

    private static final String[] RESULT_PATHS = {
            "/sdcard/Download/bitboo_pinghook.json",
            "/data/data/com.omer.bitboo/files/bitboo_pinghook.json",
            "/data/local/tmp/bitboo_pinghook.json"
    };

    private static final int TAB_NODES = 0;
    private static final int TAB_PLAIN = 1;
    private static final int TAB_D = 2;
    private static final int TAB_R = 3;

    private static final String[] TAB_LABELS = {"节点区", "明文区", "D系列", "R系列"};

    private TextView tvStatus;
    private TextView contentArea;
    private final TextView[] tabs = new TextView[4];
    private final String[] tabContent = new String[4];
    private int selectedTab = TAB_NODES;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.parseColor("#FF121212"));
        root.setFitsSystemWindows(true);

        // 标题行：左边标题，右边复制 + 红色垃圾桶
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

        TextView copyBtn = new TextView(this);
        copyBtn.setText("⧉");
        copyBtn.setTextSize(22);
        copyBtn.setTextColor(Color.parseColor("#FF9BD0FF"));
        copyBtn.setGravity(Gravity.CENTER);
        copyBtn.setPadding(dp(8), 0, dp(8), 0);
        copyBtn.setOnClickListener(v -> copySelected());
        titleRow.addView(copyBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));

        ImageView trash = new ImageView(this);
        trash.setImageResource(R.drawable.ic_trash_red);
        trash.setPadding(dp(10), dp(4), dp(2), dp(4));
        trash.setOnClickListener(v -> clearAll());
        titleRow.addView(trash, new LinearLayout.LayoutParams(dp(40), dp(40)));

        root.addView(titleRow);

        tvStatus = new TextView(this);
        tvStatus.setTextSize(12);
        tvStatus.setTextColor(Color.parseColor("#FFB0B0B0"));
        tvStatus.setPadding(0, dp(6), 0, dp(10));
        root.addView(tvStatus);

        // ---- 四个胶囊 ----
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tabRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38));
        tabRowLp.bottomMargin = dp(8);
        tabRow.setLayoutParams(tabRowLp);
        for (int i = 0; i < tabs.length; i++) {
            final int index = i;
            TextView tab = new TextView(this);
            tab.setText(TAB_LABELS[i]);
            tab.setTextSize(13);
            tab.setGravity(Gravity.CENTER);
            tab.setSingleLine(true);
            tab.setOnClickListener(v -> selectTab(index));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            tabRow.addView(tab, lp);
            tabs[i] = tab;
        }
        root.addView(tabRow);

        // ---- 内容框 ----
        contentArea = makeArea();
        root.addView(frame(contentArea), weightParams(1));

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
        selectTab(selectedTab);
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
    }

    // ------------------------------------------------------------------ UI 构建
    private void selectTab(int index) {
        selectedTab = index;
        for (int i = 0; i < tabs.length; i++) {
            TextView tab = tabs[i];
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(19));
            if (i == index) {
                bg.setColor(Color.parseColor("#FF2E7DD1"));
                tab.setTextColor(Color.WHITE);
            } else {
                bg.setColor(Color.parseColor("#FF1B1B1B"));
                bg.setStroke(dp(1), Color.parseColor("#FF555555"));
                tab.setTextColor(Color.parseColor("#FF9BD0FF"));
            }
            tab.setBackground(bg);
        }
        contentArea.setText(tabContent[index] == null ? "" : tabContent[index]);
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

    private void copySelected() {
        String text = tabContent[selectedTab] == null ? "" : tabContent[selectedTab];
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("bitboo", text));
        Toast.makeText(this, "已复制" + TAB_LABELS[selectedTab], Toast.LENGTH_SHORT).show();
    }

    /** 顶部红色垃圾桶：清空所有抓到的信息（事件 prefs + hook 的结果文件 + 界面） */
    private void clearAll() {
        try {
            getSharedPreferences(ResultReceiver.PREFS, MODE_PRIVATE).edit().clear().apply();
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < tabContent.length; i++) tabContent[i] = "";
        contentArea.setText("");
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
            for (int i = 0; i < tabContent.length; i++) tabContent[i] = "";
            contentArea.setText("");
            return;
        }
        try {
            JSONArray nodes = new JSONObject(json).optJSONArray("nodes");
            StringBuilder nsb = new StringBuilder();
            StringBuilder psb = new StringBuilder();
            List<String> dLinks = new ArrayList<>();
            List<String> rLinks = new ArrayList<>();
            if (nodes != null) {
                for (int i = 0; i < nodes.length(); i++) {
                    JSONObject o = nodes.getJSONObject(i);
                    String name = o.optString("name");
                    String mode = bitbooModeOf(o);
                    String share = o.optString("share", "");
                    String normalized = normalizeShare(share, mode);

                    nsb.append(name).append(" [")
                            .append(o.optString("proto", "?")).append("]\n");
                    if (!normalized.isEmpty()) nsb.append(normalized).append("\n");
                    String err = o.optString("error", "");
                    if (!err.isEmpty()) nsb.append("  error: ").append(err).append("\n");
                    nsb.append("\n");

                    psb.append(name).append("\n")
                            .append(o.optString("plain", "")).append("\n\n");

                    if ("D".equals(mode) && !normalized.isEmpty()) dLinks.add(normalized);
                    if ("R".equals(mode) && !normalized.isEmpty()) rLinks.add(normalized);
                }
            }
            tabContent[TAB_NODES] = nsb.toString().trim();
            tabContent[TAB_PLAIN] = psb.toString().trim();
            tabContent[TAB_D] = joinLines(dLinks);
            tabContent[TAB_R] = joinLines(rLinks);
            contentArea.setText(tabContent[selectedTab] == null ? "" : tabContent[selectedTab]);
        } catch (Throwable t) {
            tabContent[TAB_NODES] = json;
            tabContent[TAB_PLAIN] = "";
            tabContent[TAB_D] = "";
            tabContent[TAB_R] = "";
            contentArea.setText(json);
        }
    }

    /** Determine bitboo-D / bitboo-R from the stored node JSON, with link fallback. */
    private static String bitbooModeOf(JSONObject o) {
        String bitboo = o.optString("bitboo", "");
        if ("D".equalsIgnoreCase(bitboo)) return "D";
        if ("R".equalsIgnoreCase(bitboo)) return "R";
        String proto = o.optString("proto", "");
        if ("bitboo-D".equalsIgnoreCase(proto)) return "D";
        if ("bitboo-R".equalsIgnoreCase(proto)) return "R";
        String plain = o.optString("plain", "");
        try {
            JSONObject root = new JSONObject(plain);
            JSONObject stream = root.optJSONObject("stream");
            if (stream == null) stream = root;
            JSONObject relay = stream.optJSONObject("relay");
            if (relay != null) {
                String rt = relay.optString("type", "");
                if ("bitmux".equals(rt)) return "R";
                if ("xhttp".equals(rt) && !relay.optString("psk", "").isEmpty()) return "D";
            }
        } catch (Throwable ignored) {
        }
        String share = o.optString("share", "");
        String lower = share.toLowerCase();
        if (lower.contains("bitboo-r")) return "R";
        if (lower.contains("bitboo-d")) return "D";
        return "";
    }

    /** Ensure the share link carries %23bitboo-D / %23bitboo-R in the UUID. */
    private static String normalizeShare(String share, String mode) {
        if (share == null || share.isEmpty()) return "";
        if (!"D".equals(mode) && !"R".equals(mode)) return share;
        String token = "D".equals(mode) ? "%23bitboo-D" : "%23bitboo-R";
        int scheme = share.indexOf("://");
        int at = scheme < 0 ? -1 : share.indexOf('@', scheme + 3);
        if (at < 0) return share;
        String head = share.substring(0, at);
        String tail = share.substring(at);
        // Remove any switch accidentally appended to the name fragment or already in userinfo.
        tail = tail.replace("%23bitboo-D", "").replace("%23bitboo-R", "")
                .replace("#bitboo-D", "").replace("#bitboo-R", "")
                .replace("%23bitboo-d", "").replace("%23bitboo-r", "");
        if (!head.toLowerCase().contains("bitboo-")) head = head + token;
        return head + tail;
    }

    private static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }
        return sb.toString();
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
