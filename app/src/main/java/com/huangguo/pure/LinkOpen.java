package com.huangguo.pure;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 从分享文本 / URL 中提取剧集数字 id（纯 Java，可单测） */
public final class LinkOpen {

    private static final Pattern URL_ID = Pattern.compile(
            "(?:https?://[^\\s<>\"']+)?/(?:video|detail|play)/([0-9]{1,12})(?:[/?#\\s<>\"']|$)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern QUERY_ID = Pattern.compile(
            "[?&](?:video_id|vid|id)=([0-9]{1,12})(?:&|\\s|$)", Pattern.CASE_INSENSITIVE);

    private LinkOpen() {
    }

    public static long extractVideoId(String text) {
        if (text == null || text.isEmpty()) return 0L;
        Matcher m = URL_ID.matcher(text);
        if (m.find()) {
            try {
                return Long.parseLong(m.group(1));
            } catch (Exception ignored) {
            }
        }
        Matcher q = QUERY_ID.matcher(text);
        if (q.find() && text.contains("http")) {
            try {
                return Long.parseLong(q.group(1));
            } catch (Exception ignored) {
            }
        }
        return 0L;
    }
}
