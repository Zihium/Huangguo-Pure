package com.huangguo.pure;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;

/** SHA-256 计算与 Release asset digest（形如 sha256:xxxx）比对；纯 Java，可跑 JVM 单测 */
public final class HashCheck {

    private HashCheck() {
    }

    /** 解析 GitHub Releases asset.digest 字段，取出小写 64 位 hex；无法识别返回 null */
    public static String expectedHex(String digestField) {
        if (digestField == null) return null;
        String s = digestField.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("sha256:")) s = s.substring("sha256:".length()).trim();
        if (s.length() != 64) return null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return null;
        }
        return s;
    }

    public static String sha256Hex(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            return sha256Hex(in);
        }
    }

    public static String sha256Hex(InputStream in) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        return toHex(md.digest());
    }

    public static boolean matches(File f, String digestField) {
        String expected = expectedHex(digestField);
        if (expected == null) return true;   // 旧 Release 没有 digest 字段时不阻断
        try {
            return expected.equals(sha256Hex(f));
        } catch (Exception e) {
            return false;
        }
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte v : b) sb.append(String.format(Locale.ROOT, "%02x", v & 0xff));
        return sb.toString();
    }
}
