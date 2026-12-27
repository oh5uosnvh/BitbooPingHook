package com.bitboo.pinghook;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.widget.Button;
import android.widget.TextView;

/**
 * 控制面板：
 *   - 申请「显示在其他应用上层」权限（悬浮窗要它，且要授权给 **本模块**）
 *   - 启动/停止 OverlayService（悬浮窗跑在模块自己的进程里）
 *   - 说明操作步骤
 */
public class MainActivity extends Activity {

    private TextView tvStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);
        tvStatus = findViewById(R.id.tv_status);

        Button btn = findViewById(R.id.btn_export);
        btn.setText("开启悬浮球 / 授权悬浮窗");
        btn.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(this)) {
                pendingStart = true;
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
                return;
            }
            // Android 11+ 读 /sdcard/Download 需要「所有文件访问」；被拒绝也没事，
            // 还有 prefs XML 那条路兜底。
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    pendingStart = true;
                    startActivity(i);
                    tvStatus.setText("请打开「所有文件访问」权限");
                    return;
                } catch (Throwable ignored) {
                }
            }
            startOverlay();
        });
    }

    private boolean pendingStart = false;

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingStart && Settings.canDrawOverlays(this)
                && (Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager())) {
            pendingStart = false;
            startOverlay();
            return;
        }
        if (Settings.canDrawOverlays(this)) {
            tvStatus.setText("悬浮窗权限已开启。点按钮开启悬浮球，然后去 Bitboo 点一次节点的延迟测试。");
        } else {
            tvStatus.setText("还没授权「显示在其他应用上层」——点按钮去设置里打开。\n"
                    + "（要授权给 BitbooPingHook 这个 App，不是 Bitboo）");
        }
    }

    private void startOverlay() {
        try {
            Intent i = new Intent(this, OverlayService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(i);
            } else {
                startService(i);
            }
            tvStatus.setText("悬浮球已开启（返回桌面也能看到）。\n"
                    + "现在打开 Bitboo，点一次节点的延迟测试/Ping，\n"
                    + "球上的数字会变成抓到的节点数，点球看内容并复制。");
        } catch (Throwable t) {
            tvStatus.setText("启动失败: " + t);
        }
    }
}
