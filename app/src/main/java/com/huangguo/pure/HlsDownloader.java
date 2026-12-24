package com.huangguo.pure;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Request;
import okhttp3.Response;

/**
 * HLS 下载器（同步执行体，由 HlsDownloadService 前台服务在工作线程调用）。
 * master 选最高码率 → 解析分片（HlsParser）→ 分片落缓存目录可断点续下 → 拼接 TS → MediaSave 落盘。
 * 改进：单分片指数退避重试、IV 按分片序号递增、取消/异常统一清理 .part 与 merged 临时文件、仅 Wi-Fi 开关。
 */
public final class HlsDownloader {

    public interface Cb {
        void onProgress(int done, int total, String note);

        void onBytes(long bytes, long total, int segDone, int segTotal, String note);

        void onDone(String uri, long size);

        void onErr(String msg);
    }

    /** 不可重试的终止异常（用户取消 / 仅 Wi-Fi 限制） */
    static final class StopException extends Exception {
        StopException(String m) {
            super(m);
        }
    }

    private HlsDownloader() {
    }

    public static void download(final android.content.Context ctx, final String hlsUrl,
                                final String series, final String fileName, final Cb cb) {
        download(ctx, hlsUrl, series, fileName, 0L, 0, 0, "", "", cb);
    }

    public static void download(final android.content.Context ctx, final String hlsUrl,
                                final String series, final String fileName,
                                final long videoId, final int ep, final int epCount,
                                final String title, final String cover, final Cb cb) {
        HlsDownloadService.enqueue(ctx, hlsUrl, series, fileName,
                videoId, ep, epCount, title, cover, cb);
    }

    /** 供前台服务工作线程执行；返回最终可播放路径/URI */
    static String runJob(Context ctx, String url, String series, String fileName,
                         Downloads.Task task, Cb cb) throws Exception {
        String base = fileName == null ? "video" : fileName.trim();
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        if (base.isEmpty()) base = "video";

        String jobKey = task != null ? task.key()
                : ("u" + Integer.toHexString((url + "|" + base).hashCode()));
        File dir = workDir(ctx, url, jobKey);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        cleanParts(dir);
        File merged = new File(dir, "merged.tmp");
        if (merged.exists()) //noinspection ResultOfMethodCallIgnored
            merged.delete();

        String text = fetchTextWithRetry(url, 3, task, ctx);
        String variant = HlsParser.masterBestVariantUrl(text, url);
        if (variant != null) {
            url = variant;
            text = fetchTextWithRetry(url, 3, task, ctx);
        }
        HlsParser.Playlist pl = HlsParser.parsePlaylist(text, url);
        int total = pl.segs.size();
        cb.onProgress(0, total, "共 " + total + " 个分片");
        cb.onBytes(0, 0, 0, total, "准备中…");

        long resumedBytes = 0L;
        int resumedCount = 0;
        for (int i = 0; i < total; i++) {
            File sf = segFile(dir, i);
            if (sf.isFile() && sf.length() > 0) {
                resumedBytes += sf.length();
                resumedCount++;
            }
        }
        long bytes = resumedBytes;
        long expect = 0L;
        if (resumedCount > 0) {
            long avg = resumedBytes / resumedCount;
            expect = Math.max(0L, avg * total);
            cb.onBytes(bytes, Math.max(bytes, expect), 0, total,
                    "续传跳过 " + resumedCount + " 个已下分片");
        }

        Map<String, byte[]> keys = new HashMap<>();
        int doneCount = 0;
        for (int i = 0; i < total; i++) {
            checkStop(ctx, task);
            File sf = segFile(dir, i);
            if (sf.isFile() && sf.length() > 0) {
                doneCount = i + 1;
            } else {
                HlsParser.Seg seg = pl.segs.get(i);
                byte[] raw = fetchBytesWithRetry(seg.url, 3, task, ctx);
                byte[] outBytes = raw;
                if (seg.keyUri != null) {
                    byte[] kb = keys.get(seg.keyUri);
                    if (kb == null) {
                        kb = fetchBytesWithRetry(seg.keyUri, 3, task, ctx);
                        if (kb.length != 16) {
                            throw new IOException("AES 密钥长度异常：" + kb.length);
                        }
                        keys.put(seg.keyUri, kb);
                    }
                    outBytes = decrypt(raw, kb, HlsParser.ivForSegment(seg.ivHex, seg.seq));
                }
                File part = new File(dir, "seg_" + i + ".part");
                try {
                    try (FileOutputStream fos = new FileOutputStream(part)) {
                        fos.write(outBytes);
                        fos.getFD().sync();
                    }
                    if (!part.renameTo(sf)) {
                        sf.delete();
                        if (!part.renameTo(sf)) throw new IOException("分片保存失败 #" + (i + 1));
                    }
                    bytes += outBytes.length;
                } finally {
                    if (part.exists()) //noinspection ResultOfMethodCallIgnored
                        part.delete();
                }
                doneCount = i + 1;
            }

            long avg = bytes / Math.max(1, doneCount);
            long guess = avg * total;
            if (guess > expect) expect = guess;
            long shown = Math.max(expect, bytes);
            cb.onBytes(bytes, shown, doneCount, total, null);
            if (task != null) {
                Downloads.progress(ctx, task, bytes, shown, doneCount, total, null);
            }
            if (doneCount % 5 == 0 || doneCount == total) {
                cb.onProgress(doneCount, total, null);
            }
            dir.setLastModified(System.currentTimeMillis());
        }

        cb.onProgress(total, total, "正在合并…");
        cb.onBytes(bytes, Math.max(bytes, expect), total, total, "正在合并…");
        if (task != null) {
            Downloads.progress(ctx, task, bytes, Math.max(bytes, expect), total, total, "正在合并…");
        }
        try {
            try (FileOutputStream fos = new FileOutputStream(merged)) {
                byte[] buf = new byte[64 * 1024];
                for (int i = 0; i < total; i++) {
                    File sf = segFile(dir, i);
                    if (!sf.isFile() || sf.length() == 0) {
                        throw new IOException("分片缺失 #" + (i + 1));
                    }
                    try (java.io.FileInputStream in = new java.io.FileInputStream(sf)) {
                        int n;
                        while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                    }
                }
                fos.getFD().sync();
            }
            return MediaSave.saveDownloadFile(ctx, merged, series, base + ".ts", "video/mp2t");
        } finally {
            if (merged.exists()) //noinspection ResultOfMethodCallIgnored
                merged.delete();
            cleanParts(dir);
        }
    }

    static File workDir(Context ctx, String url, String key) {
        return new File(ctx.getCacheDir(),
                "hg_dl_job_" + key.replaceAll("[^A-Za-z0-9_-]", "_")
                        + "_" + Integer.toHexString(url.hashCode()));
    }

    static void cleanupJobDir(Context ctx, String url, String key) {
        try {
            deleteRecursive(workDir(ctx, url, key));
        } catch (Throwable ignored) {
        }
    }

    private static File segFile(File dir, int i) {
        return new File(dir, "seg_" + i + ".seg");
    }

    private static void cleanParts(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isFile() && (f.getName().endsWith(".part") || f.getName().equals("merged.tmp"))) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] ch = f.listFiles();
            if (ch != null) for (File c : ch) deleteRecursive(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    static byte[] decrypt(byte[] data, byte[] key, byte[] iv) throws Exception {
        try {
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (Exception e1) {
            try {
                Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
                return c.doFinal(data);
            } catch (Exception e2) {
                return data;
            }
        }
    }

    private static void checkStop(Context ctx, Downloads.Task task) throws StopException {
        if (task != null && task.cancelRequested) throw new StopException("用户取消");
        if (AppPrefs.wifiOnlyDl(ctx) && !isUnmetered(ctx)) {
            throw new StopException("已开启「仅 Wi-Fi 下载」，当前为移动网络，下载已暂停");
        }
    }

    static boolean isUnmetered(Context ctx) {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                return !cm.isActiveNetworkMetered();
            }
            return !cm.isActiveNetworkMetered();
        } catch (Throwable t) {
            return true;
        }
    }

    private static byte[] fetchBytesWithRetry(String url, int maxTry,
                                              Downloads.Task task, Context ctx) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= maxTry; attempt++) {
            checkStop(ctx, task);
            try {
                return fetchBytes(url);
            } catch (Exception e) {
                last = e;
                if (e instanceof StopException) throw e;
                if (attempt < maxTry) {
                    long backoff = 500L * (1L << (attempt - 1));
                    try {
                        Thread.sleep(backoff);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new StopException("下载线程中断");
                    }
                }
            }
        }
        throw last != null ? last : new IOException("分片下载失败");
    }

    private static String fetchTextWithRetry(String url, int maxTry,
                                             Downloads.Task task, Context ctx) throws Exception {
        return new String(fetchBytesWithRetry(url, maxTry, task, ctx), StandardCharsets.UTF_8);
    }

    private static byte[] fetchBytes(String url) throws Exception {
        Request req = new Request.Builder().url(url)
                .header("User-Agent", Api.UA).build();
        try (Response resp = Api.CLIENT.newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new IOException("HTTP " + resp.code());
            }
            InputStream in = resp.body().byteStream();
            long declared = resp.body().contentLength();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
                    declared > 0 && declared < (8 << 20) ? (int) declared : 64 * 1024);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            byte[] b = out.toByteArray();
            if (b.length == 0) throw new IOException("空响应分片");
            return b;
        }
    }
}
