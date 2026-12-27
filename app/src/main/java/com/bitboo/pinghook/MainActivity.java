package com.bitboo.pinghook;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 导出 UI。
 *
 * 不需要 root：Bitboo 进程里的 hook 把结果写进
 *   /data/data/com.omer.bitboo/shared_prefs/bitboo_pinghook.xml
 * 该文件被创建为 world-readable（MODE_WORLD_READABLE），所以普通 App 直接读 XML 即可。
 * 读不到就回退 /sdcard/Download/bitboo_pinghook.json。
 *
 * 注意：这里不能用 XSharedPreferences —— 它属于 Xposed API，compileOnly，
 * 运行时不在模块 APK 的类路径里。
 */
public class MainActivity extends Activity {

    private static final String PREFS_XML =
            "/data/data/com.omer.bitboo/shared_prefs/bitboo_pinghook.xml";

    private TextView tvStatus;
    private TextView tvResult;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        tvStatus = findViewById(R.id.tv_status);
        tvResult = findViewById(R.id.tv_result);

        Button btn = findViewById(R.id.btn_export);
        btn.setOnClickListener(v -> doExport());
        btn.setOnLongClickListener(v -> {
            copyToClipboard(tvResult.getText().toString());
            tvStatus.setText("已复制到剪贴板");
            return true;
        });
    }

    private void doExport() {
        String json = readPrefs();
        String source = "prefs-xml";
        if (json == null) {
            json = readExternal();
            source = "sdcard";
        }
        if (json == null) {
            tvStatus.setText("读不到 Hook 结果\n"
                    + "→ 确认 LSPosed 已启用本模块并勾选 com.omer.bitboo\n"
                    + "→ 打开 Bitboo 点一次节点的 Ping\n"
                    + "→ 再回来点导出");
            tvResult.setText("");
            return;
        }

        try {
            JSONObject root = new JSONObject(json);
            JSONArray nodes = root.optJSONArray("nodes");
            int n = nodes == null ? 0 : nodes.length();

            StringBuilder shares = new StringBuilder();
            StringBuilder clashes = new StringBuilder();
            StringBuilder report = new StringBuilder();

            for (int i = 0; i < n; i++) {
                JSONObject o = nodes.getJSONObject(i);
                String name = o.optString("name");
                String proto = o.optString("proto", "?");
                String err = o.optString("error", "");

                report.append("[").append(proto).append("] ").append(name);
                if (!err.isEmpty()) report.append("  <").append(err).append(">");
                report.append("\n");

                String share = o.optString("share", "");
                if (!share.isEmpty()) {
                    shares.append(share).append("\n");
                    report.append("  ").append(share).append("\n");
                }
                JSONObject clash = o.optJSONObject("clash");
                if (clash != null) clashes.append(clash.toString()).append("\n");
            }

            File dir = getExternalFilesDir(null);
            if (dir == null) dir = getFilesDir();
            dir = new File(dir, "bitboo");
            if (!dir.exists()) dir.mkdirs();
            writeFile(new File(dir, "bitboo_share.txt"), shares.toString());
            writeFile(new File(dir, "bitboo_clash_proxies.json"), clashes.toString());
            writeFile(new File(dir, "bitboo_full.json"), json);

            tvResult.setText(report.toString());
            tvResult.setTextColor(Color.parseColor("#1B5E20"));
            tvStatus.setText("来源: " + source + "  节点数: " + n
                    + "\n已写入: " + dir.getAbsolutePath()
                    + "\n长按结果可复制");
        } catch (Throwable t) {
            tvStatus.setText("解析失败: " + t);
            tvResult.setText(json);
        }
    }

    private String readPrefs() {
        try {
            File f = new File(PREFS_XML);
            if (!f.canRead()) return null;
            String xml = new String(readAll(f), StandardCharsets.UTF_8);
            return extractStringXml(xml, "result");
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 从 Android SharedPreferences XML 里取 <string name="key">value</string> 并反解转义 */
    private static String extractStringXml(String xml, String key) {
        String open = "<string name=\"" + key + "\">";
        int a = xml.indexOf(open);
        if (a < 0) return null;
        a += open.length();
        int b = xml.indexOf("</string>", a);
        if (b < 0) return null;
        return xml.substring(a, b)
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
    }

    private String readExternal() {
        String[] paths = {
                "/sdcard/Download/bitboo_pinghook.json",
                "/sdcard/bitboo_pinghook.json"
        };
        for (String p : paths) {
            try {
                File f = new File(p);
                if (f.canRead()) {
                    String s = new String(readAll(f), StandardCharsets.UTF_8);
                    if (!s.isEmpty()) return s;
                }
            } catch (Throwable ignored) {
            }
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

    private static void writeFile(File f, String s) throws Exception {
        FileOutputStream fos = new FileOutputStream(f);
        fos.write(s.getBytes(StandardCharsets.UTF_8));
        fos.close();
    }

    private void copyToClipboard(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("bitboo", s));
    }
}
