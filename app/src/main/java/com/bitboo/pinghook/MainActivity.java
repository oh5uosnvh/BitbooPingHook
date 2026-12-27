package com.bitboo.pinghook;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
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
import java.nio.charset.StandardCharsets;

/**
 * 读取 hook 落盘的结果并展示：
 *   上半 = 节点区（协议 + 分享链接）
 *   下半 = 明文区（解密后的 JSON）
 *   底部一个「复制当前区域」按钮，复制你点选的那一区。
 *
 * 结果文件（hook 在 Bitboo 进程写）：
 *   /data/local/tmp/bitboo_pinghook.json      （首选）
 *   /sdcard/Download/bitboo_pinghook.json
 *   /sdcard/bitboo_pinghook.json
 */
public class MainActivity extends Activity {

    private static final String[] RESULT_PATHS = {
            "/data/local/tmp/bitboo_pinghook.json",
            "/sdcard/Download/bitboo_pinghook.json",
            "/sdcard/bitboo_pinghook.json",
            "/data/data/com.omer.bitboo/files/bitboo_pinghook.json"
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

        root.setBackgroundColor(Color.parseColor("#FF121212"));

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
        LinearLayout.LayoutParams lpNode = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(170));
        root.addView(svNode, lpNode);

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

    private void load() {
        String json = null;
        String source = null;
        for (String p : RESULT_PATHS) {
            try {
                File f = new File(p);
                if (f.canRead() && f.length() > 0) {
                    json = new String(readAll(f), StandardCharsets.UTF_8);
                    source = p;
                    break;
                }
            } catch (Throwable ignored) {
            }
        }
        if (json == null) {
            tvStatus.setText("还没有抓到数据。\n"
                    + "1. LSPosed 启用本模块并勾选 com.omer.bitboo\n"
                    + "2. 打开 Bitboo，点一次节点的延迟测试/Ping\n"
                    + "3. 回到这里（会自动刷新）");
            nodeArea.setText("");
            plainArea.setText("");
            return;
        }

        try {
            JSONObject root = new JSONObject(json);
            JSONArray nodes = root.optJSONArray("nodes");
            int n = nodes == null ? 0 : nodes.length();
            tvStatus.setText("来源: " + source + "  节点数: " + n);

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
