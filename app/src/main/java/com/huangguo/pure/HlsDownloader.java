package com.huangguo.pure;

import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Request;
import okhttp3.Response;

/**
 * HLS 下载器：master 清单自动选最高 BANDWIDTH 变体 → 拉分片清单 →
 * AES-128 解密 → 边下边写临时 TS（不再整段占内存）→ 直接落盘为 .ts。
 * 不转 MP4：mp4 的 moov 索引在文件末尾，配 content:// 的 seek 在部分机型上
 * 会反复缓冲、画面卡在第一帧；TS 是流式容器，ExoPlayer 播本地 TS 无此问题。
 * 最终经 MediaSave 落到 Download/Huangguo/<剧名>/。
 *
 * 进度：按已下载字节上报（总大小用分片均值推算），同时更新 Downloads 通知栏。
 */
public final class HlsDownloader {

    public interface Cb {
        /** 旧接口：仅分片计数 */
        void onProgress(int done, int total, String note);

        /** 字节进度：bytes 已下载 / total 预计总量；取消时 requested 为 true */
        void onBytes(long bytes, long total, int segDone, int segTotal, String note);

        /** uri 可直接播放（content:// 或绝对路径） */
        void onDone(String uri, long size);

        void onErr(String msg);
    }

    private static final Pattern KEY_LINE = Pattern.compile(
            "EXT-X-KEY:([^\\n]*)");
    private static final Pattern ATTR = Pattern.compile(
            "([A-Z0-9-]+)=(?:\"([^\"]*)\"|([^,\\s]*))");
    private static final Pattern VARIANT = Pattern.compile(
            "#EXT-X-STREAM-INF:([^\\n]*)\\n([^#\\n][^\\n]*)");

    private HlsDownloader() {
    }

    /** 旧签名：不带任务（不更新通知栏） */
    public static void download(final android.content.Context ctx, final String hlsUrl,
                                final String series, final String fileName, final Cb cb) {
        download(ctx, hlsUrl, series, fileName, 0L, 0, 0, "", "", cb);
    }

    /**
     * 带剧集信息的下载：videoId/ep 用于通知栏与「我的-离线缓存」进度条。
     * videoId &lt;= 0 时只走回调，不建任务。
     */
    public static void download(final android.content.Context ctx, final String hlsUrl,
                                final String series, final String fileName,
                                final long videoId, final int ep, final int epCount,
                                final String title, final String cover, final Cb cb) {
        new Thread(() -> {
            Downloads.Task task = null;
            try {
                if (videoId > 0 && ep > 0) {
                    task = Downloads.begin(ctx, videoId, ep,
                            series, fileName, epCount, title, cover);
                    Downloads.requestPermission(ctx instanceof android.app.Activity
                            ? (android.app.Activity) ctx : null);
                }
                String path = run(ctx, hlsUrl, series, fileName, task, cb);
                long size = MediaSave.sizeOf(ctx, path);
                if (size <= 0 && path != null && !path.contains("://")) {
                    size = new File(path).length();
                }
                if (task != null) Downloads.finish(ctx, task, size);
                Downloads.Task finalTask = task;
                long finalSize = size;
                if (ctx instanceof android.app.Activity) {
                    ((android.app.Activity) ctx).runOnUiThread(
                            () -> cb.onDone(path, finalSize));
                } else {
                    cb.onDone(path, finalSize);
                }
                return;
            } catch (Exception e) {
                String msg = e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : ": " + e.getMessage());
                if (task != null) Downloads.fail(ctx, task, msg);
                cb.onErr(msg);
            }
        }, "hls-dl").start();
    }

    private static String run(android.content.Context ctx, String url, String series,
                              String fileName, Downloads.Task task, Cb cb) throws Exception {
        // 基础文件名：调用方可能带 .ts / .mp4 后缀，统一剥掉再按产物补
        String base = fileName == null ? "video" : fileName.trim();
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        if (base.isEmpty()) base = "video";

        String text = fetchText(url);
        // master 清单：选最高码率变体再拉一层
        Matcher vm = VARIANT.matcher(text);
        long bestBw = -1;
        String bestUri = null;
        while (vm.find()) {
            String attrs = vm.group(1);
            long bw = 0;
            Matcher am = ATTR.matcher(attrs);
            while (am.find()) {
                if (am.group(1).equals("BANDWIDTH")) {
                    try {
                        bw = Long.parseLong((am.group(2) != null ? am.group(2) : am.group(3)).trim());
                    } catch (Exception ignored) {
                    }
                }
            }
            if (bw > bestBw) {
                bestBw = bw;
                bestUri = vm.group(2).trim();
            }
        }
        if (bestUri != null) {
            URI base0 = new URI(url);
            String child = base0.resolve(bestUri).toString();
            text = fetchText(child);
            url = child;
        }
        if (!text.contains("#EXTINF")) throw new Exception("不是有效的分片清单");

        // 分片 + 解密参数
        List<String> segs = new ArrayList<>();
        String keyUri = null;
        String keyIv = null;
        long mediaSeq = 0;
        Matcher km = KEY_LINE.matcher(text);
        if (km.find()) {
            Matcher am = ATTR.matcher(km.group(1));
            while (am.find()) {
                String k = am.group(1);
                String v = am.group(2) != null ? am.group(2) : am.group(3);
                if (k.equals("URI")) keyUri = v;
                if (k.equals("IV")) keyIv = v;
            }
        }
        Matcher sm = Pattern.compile("#EXT-X-MEDIA-SEQUENCE:(\\d+)").matcher(text);
        if (sm.find()) mediaSeq = Long.parseLong(sm.group(1));

        URI baseUri = new URI(url);
        for (String line : text.split("\\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            segs.add(baseUri.resolve(line).toString());
        }
        if (segs.isEmpty()) throw new Exception("清单里没有分片");

        SecretKeySpec key = null;
        byte[] iv = ivFrom(keyIv, mediaSeq);
        if (keyUri != null) {
            byte[] kb = fetchBytes(baseUri.resolve(keyUri).toString());
            key = new SecretKeySpec(kb, "AES");
        }

        int total = segs.size();
        cb.onProgress(0, total, "开始下载 " + total + " 个分片");
        cb.onBytes(0, 0, 0, total, "连接中…");
        File tmpTs = new File(ctx.getCacheDir(),
                "hg_dl_" + System.currentTimeMillis() + ".ts");
        Cipher cipher = null;
        if (key != null) {
            cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(iv));
        }
        long bytes = 0L;
        long expect = 0L;
        try (FileOutputStream out = new FileOutputStream(tmpTs)) {
            for (int i = 0; i < total; i++) {
                if (task != null && task.cancelRequested) {
                    throw new Exception("用户取消");
                }
                byte[] seg = fetchBytes(segs.get(i));
                if (cipher != null) {
                    try {
                        seg = cipher.doFinal(seg);
                    } catch (Exception de) {
                        // 单片解密失败按原样写入，宁多勿缺
                    }
                }
                out.write(seg, 0, seg.length);
                bytes += seg.length;
                // 总量估算：已下完 3 片用均值，否则用首片外推；只增不减，别让进度条倒退
                long avg = bytes / (i + 1);
                long guess = avg * total;
                if (guess > expect) expect = guess;
                long shown = Math.max(expect, bytes);
                cb.onBytes(bytes, shown, i + 1, total, null);
                if (task != null) {
                    Downloads.progress(ctx, task, bytes, shown, i + 1, total, null);
                }
                if (i % 10 == 0 || i == total - 1) cb.onProgress(i + 1, total, null);
            }
        }
        cb.onProgress(total, total, "正在保存…");
        cb.onBytes(bytes, Math.max(bytes, expect), total, total, "正在保存…");
        if (task != null) {
            Downloads.progress(ctx, task, bytes, Math.max(bytes, expect), total, total, "正在保存…");
        }

        // 直接存原始拼接 TS：TS 是流式容器，没有 mp4 那种「moov 在末尾」的 seek 问题，
        // ExoPlayer 播本地 TS 不会卡第一帧。每个分片的重复 PAT/PMT 不影响解码。
        try {
            return MediaSave.saveDownloadFile(ctx, tmpTs, series, base + ".ts", "video/mp2t");
        } finally {
            tmpTs.delete();
        }
    }

    // ---------------------------------------------------------------- 工具

    private static byte[] ivFrom(String hex, long mediaSeq) {
        if (hex != null && !hex.isEmpty()) {
            String h = hex.startsWith("0x") || hex.startsWith("0X") ? hex.substring(2) : hex;
            byte[] out = new byte[16];
            for (int i = 0; i < 16; i++) {
                int start = i * 2;
                if (start + 2 > h.length()) break;
                out[i] = (byte) Integer.parseInt(h.substring(start, start + 2), 16);
            }
            return out;
        }
        byte[] out = new byte[16];
        for (int i = 15; i >= 0; i--) {
            out[i] = (byte) (mediaSeq & 0xFF);
            mediaSeq >>>= 8;
        }
        return out;
    }

    private static String fetchText(String url) throws Exception {
        return new String(fetchBytes(url), StandardCharsets.UTF_8);
    }

    private static byte[] fetchBytes(String url) throws Exception {
        Request req = new Request.Builder().url(url)
                .header("User-Agent", Api.UA).build();
        try (Response resp = Api.CLIENT.newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new Exception("HTTP " + (resp.code()) + " " + url);
            }
            InputStream in = resp.body().byteStream();
            long declared = resp.body().contentLength();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
                    declared > 0 && declared < (8 << 20) ? (int) declared : 64 * 1024);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
