package com.bitboo.pinghook;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

/**
 * 悬浮窗跑在 **模块自己的进程** 里 —— 这样 TYPE_APPLICATION_OVERLAY
 * 判的是模块（com.bitboo.pinghook）自己的 SYSTEM_ALERT_WINDOW 权限，
 * 用户在设置里给模块授权就够，不需要 Bitboo 有悬浮窗权限。
 *
 * Hook 端（Bitboo 进程）把结果写进 /sdcard/Download/bitboo_pinghook.json
 * 和 /data/data/com.omer.bitboo/shared_prefs/bitboo_pinghook.xml，
 * 本 service 每秒轮询，数据一变就更新球上的数字和面板内容。
 */
public class OverlayService extends Service {

    private static final String TAG = "BitbooPingHookOverlay";
    private static final String CHANNEL = "bitboo_overlay";
    private static final int NOTI_ID = 0x7b1b;
    private static final String PREFS_XML =
            "/data/data/com.omer.bitboo/shared_prefs/bitboo_pinghook.xml";

    private WindowManager wm;
    private TextView ball;
    private View panel;
    private String lastJson = "";
    private int count = 0;
    private long lastStamp = 0;
    private final Handler h = new Handler(Looper.getMainLooper());

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            try {
                refresh();
            } catch (Throwable t) {
                Log.w(TAG, "poll", t);
            }
            h.postDelayed(this, 1000);
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTI_ID, buildNotification(),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTI_ID, buildNotification());
        }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        addBall();
        h.post(poll);
    }

    @Override
    public void onDestroy() {
        h.removeCallbacks(poll);
        if (panel != null) {
            try { wm.removeView(panel); } catch (Throwable ignored) {}
            panel = null;
        }
        if (ball != null) {
            try { wm.removeView(ball); } catch (Throwable ignored) {}
            ball = null;
        }
        super.onDestroy();
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "BitbooPingHook 悬浮窗",
                    NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return b.setContentTitle("BitbooPingHook")
                .setContentText("悬浮球已开启 — 打开 Bitboo 点一次延迟测试")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private int overlayType() {
        if (Build.VERSION.SDK_INT >= 26) {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        }
        return WindowManager.LayoutParams.TYPE_PHONE;
    }

    private void addBall() {
        ball = new TextView(this);
        ball.setText("0");
        ball.setTextColor(Color.WHITE);
        ball.setTextSize(14);
        ball.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor("#E6007AFF"));
        ball.setBackground(bg);
        ball.setPadding(10, 10, 10, 10);

        int size = dp(48);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                size, size, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.x = dp(12);
        lp.y = dp(220);

        wm.addView(ball, lp);
        drag(ball, lp);
        ball.setOnClickListener(v -> togglePanel());
    }

    private void drag(View v, WindowManager.LayoutParams lp) {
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

    private void togglePanel() {
        if (panel != null) {
            try { wm.removeView(panel); } catch (Throwable ignored) {}
            panel = null;
            return;
        }
        panel = buildPanel();
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(460),
                overlayType(), WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        try {
            wm.addView(panel, lp);
        } catch (Throwable t) {
            Log.w(TAG, "panel", t);
            panel = null;
        }
    }

    private View buildPanel() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F21B1B1B"));
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        TextView bar = new TextView(this);
        bar.setText("BitbooPingHook  点此关闭");
        bar.setTextColor(Color.WHITE);
        bar.setTextSize(15);
        bar.setOnClickListener(v -> togglePanel());
        root.addView(bar);

        ScrollView sv = new ScrollView(this);
        TextView content = new TextView(this);
        content.setTextColor(Color.parseColor("#DDFFFFFF"));
        content.setTextSize(11);
        content.setTypeface(Typeface.MONOSPACE);
        content.setTextIsSelectable(true);
        content.setId(android.R.id.text1);
        content.setTag("content");
        sv.addView(content);
        root.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(300)));

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);

        Button b1 = mkBtn("复制全部");
        Button b2 = mkBtn("复制链接");
        Button b3 = mkBtn("复制Clash");
        btns.addView(b1);
        btns.addView(b2);
        btns.addView(b3);
        root.addView(btns);

        b1.setOnClickListener(v -> copy(buildAllText(), "已复制全部"));
        b2.setOnClickListener(v -> copy(buildShares(), "已复制分享链接"));
        b3.setOnClickListener(v -> copy(buildClash(), "已复制 Clash 配置"));

        content.setText(buildAllText());
        return root;
    }

    private Button mkBtn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(12);
        b.setAllCaps(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lp.setMargins(3, 0, 3, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void copy(String text, String msg) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("bitboo", text));
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private void refresh() {
        String json = readResult();
        if (json == null || json.equals(lastJson)) return;
        long stamp = 0;
        try {
            stamp = new JSONObject(json).optLong("ts", 0);
        } catch (Throwable ignored) {}
        lastJson = json;
        lastStamp = stamp;
        try {
            JSONArray nodes = new JSONObject(json).optJSONArray("nodes");
            count = nodes == null ? 0 : nodes.length();
        } catch (Throwable t) {
            count = 0;
        }
        if (ball != null) ball.setText(String.valueOf(count));
        if (panel != null) {
            View c = panel.findViewWithTag("content");
            if (c instanceof TextView) ((TextView) c).setText(buildAllText());
        }
    }

    private String readResult() {
        // 1) prefs XML 优先 —— world-readable，不需要存储权限
        try {
            File f = new File(PREFS_XML);
            if (f.canRead()) {
                String xml = new String(readAll(f), StandardCharsets.UTF_8);
                String open = "<string name=\"result\">";
                int a = xml.indexOf(open);
                if (a >= 0) {
                    a += open.length();
                    int b = xml.indexOf("</string>", a);
                    if (b > a) {
                        return xml.substring(a, b)
                                .replace("&lt;", "<").replace("&gt;", ">")
                                .replace("&quot;", "\"").replace("&apos;", "'")
                                .replace("&amp;", "&");
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // 2) sdcard 备份
        String[] paths = {
                "/sdcard/Download/bitboo_pinghook.json",
                "/sdcard/bitboo_pinghook.json",
                "/data/local/tmp/bitboo_pinghook.json"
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

    private String buildAllText() {
        if (lastJson == null || lastJson.isEmpty()) {
            return "还没有抓到数据\n→ 打开 Bitboo，点一次节点的延迟测试/Ping";
        }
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

    private String buildShares() {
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

    private String buildClash() {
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

    private int dp(int v) {
        return (int) (getResources().getDisplayMetrics().density * v);
    }
}
