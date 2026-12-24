package com.huangguo.pure;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** HLS m3u8 解析与 AES-128 IV 计算（纯 Java，可 JVM 单测） */
public final class HlsParser {

    private static final Pattern KEY_LINE = Pattern.compile("#EXT-X-KEY:([^\\n]*)");
    private static final Pattern ATTR = Pattern.compile(
            "([A-Z0-9-]+)=(?:\"([^\"]*)\"|([^,\\s]*))");
    private static final Pattern VARIANT = Pattern.compile(
            "#EXT-X-STREAM-INF:([^\\n]*)\\n([^#\\n][^\\n]*)");
    private static final Pattern MEDIA_SEQ = Pattern.compile("#EXT-X-MEDIA-SEQUENCE:(\\d+)");

    private HlsParser() {
    }

    public static final class Seg {
        public final String url;
        public final String keyUri;
        public final String ivHex;
        public final long seq;

        Seg(String url, String keyUri, String ivHex, long seq) {
            this.url = url;
            this.keyUri = keyUri;
            this.ivHex = ivHex;
            this.seq = seq;
        }
    }

    public static final class Playlist {
        public final List<Seg> segs = new ArrayList<>();
        public String keyUri;
        public long mediaSeq;
    }

    /** 若文本是 master 清单，返回最高 BANDWIDTH 变体的绝对 URL；否则返回 null */
    public static String masterBestVariantUrl(String text, String playlistUrl) {
        if (text == null) return null;
        Matcher vm = VARIANT.matcher(text);
        long bestBw = -1;
        String bestUri = null;
        while (vm.find()) {
            long bw = 0;
            Matcher am = ATTR.matcher(vm.group(1));
            while (am.find()) {
                if ("BANDWIDTH".equals(am.group(1))) {
                    try {
                        String raw = am.group(2) != null ? am.group(2) : am.group(3);
                        bw = Long.parseLong(raw.trim());
                    } catch (Exception ignored) {
                    }
                }
            }
            if (bw > bestBw) {
                bestBw = bw;
                bestUri = vm.group(2).trim();
            }
        }
        if (bestUri == null) return null;
        try {
            return new URI(playlistUrl).resolve(bestUri).toString();
        } catch (Exception e) {
            return bestUri;
        }
    }

    public static Playlist parsePlaylist(String text, String playlistUrl) throws Exception {
        Playlist p = new Playlist();
        if (text == null || !text.contains("#EXTINF")) {
            throw new Exception("不是有效的分片清单");
        }
        Matcher mm = MEDIA_SEQ.matcher(text);
        if (mm.find()) {
            try {
                p.mediaSeq = Long.parseLong(mm.group(1));
            } catch (Exception ignored) {
            }
        }
        String curKeyUri = null;
        String curIv = null;
        Matcher km = KEY_LINE.matcher(text);
        int lastKeyEnd = 0;
        URI baseUri = new URI(playlistUrl);

        // 逐行解析，保证 KEY 只作用于它后面的分片
        String[] lines = text.split("\\n");
        long seq = p.mediaSeq;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-KEY:")) {
                Matcher am = ATTR.matcher(line.substring("#EXT-X-KEY:".length()));
                String method = "";
                String ku = null;
                String iv = null;
                while (am.find()) {
                    String k = am.group(1);
                    String v = am.group(2) != null ? am.group(2) : am.group(3);
                    if ("METHOD".equals(k)) method = v == null ? "" : v;
                    if ("URI".equals(k)) ku = v;
                    if ("IV".equals(k)) iv = v;
                }
                if ("NONE".equalsIgnoreCase(method)) {
                    curKeyUri = null;
                    curIv = null;
                } else if (ku != null) {
                    curKeyUri = baseUri.resolve(ku).toString();
                    curIv = iv;
                }
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                p.segs.add(new Seg(baseUri.resolve(line).toString(), curKeyUri, curIv, seq));
                seq++;
            }
        }
        p.keyUri = curKeyUri;
        if (p.segs.isEmpty()) throw new Exception("清单里没有分片");
        return p;
    }

    /** 第 i 个分片的 IV：显式 IV 优先，否则按分片 sequence（mediaSeq + 序号）推导 */
    public static byte[] ivForSegment(String explicitHex, long seq) {
        return ivFrom(explicitHex, seq);
    }

    public static byte[] ivFrom(String hex, long seq) {
        if (hex != null && !hex.isEmpty()) {
            String h = hex.startsWith("0x") || hex.startsWith("0X") ? hex.substring(2) : hex;
            byte[] out = new byte[16];
            for (int i = 0; i < 16 && i * 2 + 2 <= h.length(); i++) {
                out[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        }
        byte[] out = new byte[16];
        for (int i = 15; i >= 0; i--) {
            out[i] = (byte) (seq & 0xFF);
            seq >>>= 8;
        }
        return out;
    }
}
