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
 * 只有一件事：授予「显示在其他应用上层」权限。
 * 悬浮球是 hook 在 Bitboo 进程里自己挂的，跟着 Bitboo 出现/消失，不需要在这里启动。
 */
public class MainActivity extends Activity {

    private TextView tvStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);
        tvStatus = findViewById(R.id.tv_status);

        Button btn = findViewById(R.id.btn_export);
        btn.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
                return;
            }
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                    return;
                } catch (Throwable ignored) {
                }
            }
            tvStatus.setText("权限已就绪。打开 Bitboo，点一次节点的延迟测试，悬浮球上会显示节点数。");
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Settings.canDrawOverlays(this)) {
            tvStatus.setText("悬浮窗权限已开启。打开 Bitboo 点一次节点的延迟测试。");
        } else {
            tvStatus.setText("还没授权「显示在其他应用上层」——点按钮去设置里打开。\n"
                    + "（授权给 BitbooPingHook，不是 Bitboo）");
        }
    }
}
