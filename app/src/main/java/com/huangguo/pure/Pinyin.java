package com.huangguo.pure;

import android.os.Build;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 轻量拼音匹配：不内置字表、不增加安装包体积。
 *
 * Android 10+ 直接借系统 ICU 的 Han-Latin 转写，把标题现算成全拼与首字母；
 * 低版本或转写不可用时自动降级为「仅原标题包含」，搜索主流程不受影响。
 * 纯规则方法（matchesForms / isLatinQuery）是 static 且不依赖 Android，可在 JVM 单测。
 */
public final class Pinyin {

    private static final Object LOCK = new Object();
    private static Object transliterator;
    private static Method transliterateMethod;
    private static boolean inited = false;
    private static final Map<Character, String> CHAR_CACHE = new HashMap<>();

    private Pinyin() {
    }

    private static void ensureInit() {
        if (inited) return;
        synchronized (LOCK) {
            if (inited) return;
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    Class<?> cls = Class.forName("android.icu.text.Transliterator");
                    Method get = cls.getMethod("getInstance", String.class);
                    Object t = get.invoke(null, "Han-Latin; Latin-ASCII; Lower");
                    if (t != null) {
                        transliterator = t;
                        transliterateMethod = cls.getMethod("transliterate", String.class);
                    }
                }
            } catch (Throwable ignored) {
            }
            inited = true;
        }
    }

    /** 当前设备是否有系统级拼音转写能力（Android 10+ 自带 ICU） */
    public static boolean available() {
        ensureInit();
        return transliterateMethod != null && transliterator != null;
    }

    private static boolean isHan(char ch) {
        return ch >= 0x4E00 && ch <= 0x9FFF;
    }

    /** 单字 → 小写全拼（无音调、仅 a-z）；无法转写返回空串。单字缓存避免重复调 ICU */
    private static String syllable(char ch) {
        ensureInit();
        if (transliterateMethod == null || transliterator == null) return "";
        synchronized (CHAR_CACHE) {
            String hit = CHAR_CACHE.get(ch);
            if (hit != null) return hit;
        }
        String out = "";
        try {
            Object r = transliterateMethod.invoke(transliterator, String.valueOf(ch));
            if (r != null) {
                String s = r.toString().toLowerCase(Locale.US);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < s.length(); i++) {
                    char c = s.charAt(i);
                    if (c >= 'a' && c <= 'z') sb.append(c);
                }
                out = sb.toString();
            }
        } catch (Throwable ignored) {
        }
        synchronized (CHAR_CACHE) {
            CHAR_CACHE.put(ch, out);
        }
        return out;
    }

    /** 标题全拼：汉字转拼音，英文字母数字保留小写，标点忽略 */
    public static String full(String title) {
        if (title == null || title.isEmpty()) return "";
        ensureInit();
        if (transliterateMethod == null || transliterator == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < title.length(); i++) {
            char ch = title.charAt(i);
            if (isHan(ch)) {
                sb.append(syllable(ch));
            } else if (ch < 128 && Character.isLetterOrDigit(ch)) {
                sb.append(Character.toLowerCase(ch));
            }
        }
        return sb.toString();
    }

    /** 标题首字母串：汉字取拼音首字母，英文字母数字保留小写 */
    public static String initials(String title) {
        if (title == null || title.isEmpty()) return "";
        ensureInit();
        if (transliterateMethod == null || transliterator == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < title.length(); i++) {
            char ch = title.charAt(i);
            if (isHan(ch)) {
                String sy = syllable(ch);
                if (!sy.isEmpty()) sb.append(sy.charAt(0));
            } else if (ch < 128 && Character.isLetterOrDigit(ch)) {
                sb.append(Character.toLowerCase(ch));
            }
        }
        return sb.toString();
    }

    /**
     * 是否是「拼音式查询」：只含英文字母、数字与空白，且至少有一个字母。
     * 中文查询走原来的服务端检索，不触发本地拼音索引。
     */
    public static boolean isLatinQuery(String q) {
        if (q == null) return false;
        boolean hasLetter = false;
        for (int i = 0; i < q.length(); i++) {
            char c = q.charAt(i);
            if (c == ' ' || c == '\t') continue;
            if (c >= 'a' && c <= 'z') {
                hasLetter = true;
            } else if (c >= 'A' && c <= 'Z' || c >= '0' && c <= '9') {
                // 数字允许（"2024" 这种由 hasLetter 决定不算拼音查询）
            } else {
                return false;
            }
        }
        return hasLetter;
    }

    /** 标题是否匹配查询（中文按原标题包含，拼音式查询兼容首字母/全拼/多段空格） */
    public static boolean matchesTitle(String title, String query) {
        if (title == null || title.isEmpty() || query == null) return false;
        String q = query.trim().toLowerCase(Locale.US);
        if (q.isEmpty()) return false;
        String lower = title.toLowerCase(Locale.US);
        if (!isLatinQuery(q)) return lower.contains(q);
        String full = full(title);
        String ini = initials(title);
        return matchesForms(lower, full, ini, q);
    }

    /**
     * 纯匹配规则（可单测）：查询按空格分段，每一段都要命中以下之一：
     * 标题原文包含 / 全拼包含 / 首字母串包含。
     * 拼音能力缺失（full、initials 为空）时等价于原标题包含。
     */
    static boolean matchesForms(String titleLower, String full, String initials, String query) {
        if (query == null) return false;
        String q = query.trim().toLowerCase(Locale.US);
        if (q.isEmpty()) return false;
        String title = titleLower == null ? "" : titleLower;
        String f = full == null ? "" : full;
        String ini = initials == null ? "" : initials;
        String[] parts = q.split("\\s+");
        for (String p : parts) {
            if (p.isEmpty()) continue;
            boolean hit = title.contains(p)
                    || (!f.isEmpty() && f.contains(p))
                    || (!ini.isEmpty() && ini.contains(p));
            if (!hit) return false;
        }
        return true;
    }
}
