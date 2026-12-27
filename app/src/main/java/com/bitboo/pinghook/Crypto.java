package com.bitboo.pinghook;

import android.util.Base64;

import java.nio.charset.StandardCharsets;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Bitboo 节点配置解密。
 *
 * 实测：AES-256-CBC，key = "bitboo8888oobtib"（16 字节，实际按 AES-128 扩展），IV 全 0，
 * 密文为 base64（可能无 padding），解密后是 JSON 链路描述。
 */
public final class Crypto {

    private static final byte[] KEY = "bitboo8888oobtib".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] IV = new byte[16];

    private Crypto() {
    }

    public static String decryptSettings(String enc) {
        if (enc == null) return null;
        String s = enc.trim();
        if (s.isEmpty()) return null;
        if (s.startsWith("enc://")) s = s.substring(6);
        try {
            byte[] data = decodeAnyBase64(s);
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(KEY, "AES"), new IvParameterSpec(IV));
            byte[] plain = c.doFinal(data);
            return new String(plain, StandardCharsets.UTF_8).trim();
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] decodeAnyBase64(String s) {
        String x = s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim();
        try {
            return Base64.decode(x, Base64.DEFAULT);
        } catch (Throwable ignored) {
            String clean = x.replaceAll("[^A-Za-z0-9+/=_-]", "");
            return Base64.decode(clean, Base64.URL_SAFE);
        }
    }

    public static String b64UrlNoPad(String s) {
        return Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }
}
