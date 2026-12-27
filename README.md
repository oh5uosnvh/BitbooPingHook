# BitbooPingHook

LSPosed 模块：Hook `com.omer.bitboo.MainActivity.bitbooPingTcp(Object[])`，
抓取点击节点 Ping 时下发的加密节点配置，AES 解密后转成 Clash / 分享链接。

## 用法

1. 安装 APK，在 LSPosed 管理器启用模块并勾选 `com.omer.bitboo`
2. 打开 Bitboo，点任意节点的 Ping
3. 打开 BitbooPingHook，点"导出解密配置"

结果同时写进：
- `/data/data/com.omer.bitboo/shared_prefs/bitboo_pinghook.xml`（world-readable）
- `/sdcard/Download/bitboo_pinghook.json`
- 导出 App 目录 `.../Android/data/com.bitboo.pinghook/files/bitboo/`

## 解密算法

AES/CBC/PKCS5Padding，key = `bitboo8888oobtib`（16 字节），IV 全 0，密文 base64。
