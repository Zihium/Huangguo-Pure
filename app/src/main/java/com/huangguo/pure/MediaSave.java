package com.huangguo.pure;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** 图片 / 视频文件写入系统相册与 Download 目录（Android 10+ 走 MediaStore，无需权限） */
public final class MediaSave {

    private MediaSave() {
    }

    /** 图片 → 相册 Pictures/Huangguo/；返回可读的保存路径描述 */
    public static String saveImage(Context c, Bitmap bmp, String fileName) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            cv.put(MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/Huangguo");
            Uri uri = c.getContentResolver()
                    .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("相册插入失败");
            try (OutputStream os = c.getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new Exception("输出流打开失败");
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, os);
            }
            return "Pictures/Huangguo/" + fileName;
        }
        File dir = new File(c.getExternalFilesDir(Environment.DIRECTORY_PICTURES),
                "Huangguo");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, fileName);
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, os);
        }
        return out.getAbsolutePath();
    }

    /** 视频 / 任意文件 → Download/Huangguo/<series>/；返回可读的保存路径描述 */
    public static String saveDownload(Context c, byte[] data, String series, String fileName)
            throws Exception {
        String rel = "Huangguo/" + sanitize(series);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Downloads.MIME_TYPE, "video/mp2t");
            cv.put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/" + rel);
            Uri uri = c.getContentResolver()
                    .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("Download 插入失败");
            try (OutputStream os = c.getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new Exception("输出流打开失败");
                os.write(data);
            }
            // 必须返回 content:// URI：返回 "Download/xxx" 这种相对路径，
            // 后面 File.exists 一定为 false，探活就会把缓存判成「文件丢失」
            return uri.toString();
        }
        File dir = new File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), rel);
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, fileName);
        try (FileOutputStream os = new FileOutputStream(out)) {
            os.write(data);
        }
        return out.getAbsolutePath();
    }

    /** 大文件流式落盘 → Download/Huangguo/<series>/（不把整个文件读进内存） */
    public static String saveDownloadFile(Context c, File src, String series,
                                          String fileName, String mime) throws Exception {
        String rel = "Huangguo/" + sanitize(series);
        if (Build.VERSION.SDK_INT >= 29) {
            String relative = Environment.DIRECTORY_DOWNLOADS + "/" + rel;
            // 同名条目先删掉：MediaStore 遇到重名会自动存成「第1集 (1).mp4」，
            // 反复重下会在 Download 里堆一串同名副本，播放时还会查到旧的那一个
            deleteExisting(c, relative, fileName);
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Downloads.MIME_TYPE, mime);
            cv.put(MediaStore.Downloads.RELATIVE_PATH, relative);
            Uri uri = c.getContentResolver()
                    .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("Download 插入失败");
            try (OutputStream os = c.getContentResolver().openOutputStream(uri);
                 InputStream in = new FileInputStream(src)) {
                if (os == null) throw new Exception("输出流打开失败");
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            // 必须返回 content:// URI：相对路径交给播放器会变成不存在的 /Download/...
            return uri.toString();
        }
        File dir = new File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), rel);
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, fileName);
        try (FileOutputStream os = new FileOutputStream(out);
             InputStream in = new FileInputStream(src)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
        return out.getAbsolutePath();
    }

    /** 删掉 MediaStore 里同目录同名的旧条目（重下时避免 (1)(2) 副本） */
    private static void deleteExisting(Context c, String relative, String name) {
        try (android.database.Cursor cur = c.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.RELATIVE_PATH + "=? AND "
                        + MediaStore.Downloads.DISPLAY_NAME + "=?",
                new String[]{relative.endsWith("/") ? relative : relative + "/", name}, null)) {
            if (cur == null) return;
            while (cur.moveToNext()) {
                long id = cur.getLong(0);
                Uri u = android.content.ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
                try {
                    c.getContentResolver().delete(u, null, null);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** 这个缓存是不是 TS 容器（新版下载为 .ts；老版本是 remux 出来的 .mp4） */
    public static boolean isTs(Context c, String stored) {
        if (stored == null || stored.isEmpty()) return false;
        try {
            String uri = resolvePlayable(c, stored);
            if (uri == null) return false;
            if (uri.startsWith("file://")) {
                return uri.toLowerCase(java.util.Locale.US).endsWith(".ts");
            }
            if (uri.startsWith("content://")) {
                try (android.database.Cursor cur = c.getContentResolver().query(
                        Uri.parse(uri),
                        new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
                        null, null, null)) {
                    if (cur != null && cur.moveToFirst()) {
                        String n = cur.getString(0);
                        return n != null && n.toLowerCase(java.util.Locale.US).endsWith(".ts");
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 删除一集缓存文件：content:// 走 MediaStore，路径走 File.delete */
    public static boolean delete(Context c, String stored) {
        if (stored == null || stored.isEmpty()) return false;
        try {
            String uri = resolvePlayable(c, stored);
            if (uri == null) return false;
            if (uri.startsWith("content://")) {
                return c.getContentResolver().delete(Uri.parse(uri), null, null) > 0;
            }
            if (uri.startsWith("file://")) {
                File f = new File(Uri.parse(uri).getPath());
                return f.isFile() && f.delete();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 文件大小：content:// 走 AssetFileDescriptor，路径走 File.length() */
    public static long sizeOf(Context c, String stored) {
        if (stored == null || stored.isEmpty()) return 0L;
        try {
            String uri = resolvePlayable(c, stored);
            if (uri == null) return 0L;
            if (uri.startsWith("content://")) {
                try (android.content.res.AssetFileDescriptor fd =
                             c.getContentResolver().openAssetFileDescriptor(
                                     Uri.parse(uri), "r")) {
                    if (fd != null && fd.getLength() > 0) return fd.getLength();
                }
                return 0L;
            }
            if (uri.startsWith("file://")) {
                return new File(Uri.parse(uri).getPath()).length();
            }
        } catch (Exception ignored) {
        }
        return 0L;
    }

    /**
     * 找已下载到 Download/Huangguo/&lt;series&gt;/&lt;fileName&gt; 的文件，返回可直接播的 uri。
     *
     * 下载走 MediaStore（Android 10+），落盘后拿到的是一串相对路径描述，
     * 播放需要 content:// —— 用 RELATIVE_PATH + DISPLAY_NAME 查一次就有。
     */
    /** 把记录里的 uri / 绝对路径 / "Download/xxx" 相对路径，统一解析成可播放的 uri */
    public static String resolvePlayable(Context c, String stored) {
        if (stored == null || stored.isEmpty()) return null;
        if (stored.contains("://")) return stored;
        if (stored.startsWith("/")) {
            // Android 10+ 分区存储：公共 Download 目录里的文件不能直接按路径读，
            // 必须换成 MediaStore 的 content://；换不到就返回 null 交给在线播放，
            // 绝不能把 file:///storage/... 这种读不了的路径丢给 ExoPlayer
            if (Build.VERSION.SDK_INT >= 29) {
                int cut = stored.indexOf("/Download/");
                if (cut >= 0) {
                    Uri q = findInDownloads(c, stored.substring(cut + 1));
                    if (q != null) return q.toString();
                    return null;
                }
            }
            File f = new File(stored);
            return f.isFile() ? Uri.fromFile(f).toString() : null;
        }
        Uri found = findInDownloads(c, stored);
        if (found != null) return found.toString();
        String p = stored.startsWith("Download/")
                ? stored.substring("Download/".length()) : stored;
        File pub = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), p);
        if (pub.isFile()) {
            // 老系统 / 有权限的机型才走路径
            return Uri.fromFile(pub).toString();
        }
        return null;
    }

    /** 探活：content:// 看长度与首字节，路径看文件大小，相对路径查 MediaStore */
    public static boolean exists(Context c, String stored) {
        if (stored == null || stored.isEmpty()) return false;
        try {
            String uri = resolvePlayable(c, stored);
            if (uri == null) return false;
            if (uri.startsWith("content://")) {
                Uri u = Uri.parse(uri);
                try (android.content.res.AssetFileDescriptor fd =
                             c.getContentResolver().openAssetFileDescriptor(u, "r")) {
                    if (fd == null) return false;
                    long len = fd.getLength();
                    if (len > 0) return true;
                    if (len < 0) {
                        try (InputStream in = fd.createInputStream()) {
                            return in != null && in.read() != -1;
                        }
                    }
                    return false;
                }
            }
            if (uri.startsWith("file://")) {
                File f = new File(Uri.parse(uri).getPath());
                return f.isFile() && f.length() > 0;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** "Download/Huangguo/剧名/第N集.mp4" → MediaStore 里的 content uri */
    static Uri findInDownloads(Context c, String relPath) {
        String p = relPath.startsWith("Download/")
                ? relPath.substring("Download/".length()) : relPath;
        int cut = p.lastIndexOf('/');
        if (cut <= 0) return null;
        String rel = Environment.DIRECTORY_DOWNLOADS + "/" + p.substring(0, cut) + "/";
        String name = p.substring(cut + 1);
        try (android.database.Cursor cur = c.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.RELATIVE_PATH + "=? AND "
                        + MediaStore.Downloads.DISPLAY_NAME + "=?",
                new String[]{rel, name}, null)) {
            if (cur != null && cur.moveToFirst()) {
                return android.content.ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, cur.getLong(0));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static String findDownloaded(Context c, String series, String fileName) {
        String rel = Environment.DIRECTORY_DOWNLOADS + "/Huangguo/" + sanitize(series) + "/";
        if (Build.VERSION.SDK_INT >= 29) {
            try (android.database.Cursor cur = c.getContentResolver().query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID},
                    MediaStore.Downloads.RELATIVE_PATH + "=? AND "
                            + MediaStore.Downloads.DISPLAY_NAME + "=?",
                    new String[]{rel, fileName}, null)) {
                if (cur != null && cur.moveToFirst()) {
                    long id = cur.getLong(0);
                    android.net.Uri u = android.content.ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
                    return u.toString();
                }
            } catch (Exception ignored) {
                // 查不到就走下面的私有目录
            }
        } else {
            File direct = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS),
                    "Huangguo/" + sanitize(series) + "/" + fileName);
            if (direct.exists()) return direct.getAbsolutePath();
        }
        File appDir = new File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                "Huangguo/" + sanitize(series) + "/" + fileName);
        if (appDir.exists()) return appDir.getAbsolutePath();
        return null;
    }

    /**
     * 按「剧名 + 第几集」现找一集：不依赖数据库里存的 uri。
     *
     * 老版本下载器存的是相对路径，后来又有「第1集 (1).mp4」这种重名副本，
     * 记录一旦失效就只能靠这里把文件重新找回来。先精确匹配
     * 「第N集.mp4 / .ts」，再放宽到包含「第N集」的任意后缀。
     */
    public static String findByEpisode(Context c, String series, int ep) {
        if (ep <= 0) return null;
        String safe = sanitize(series);
        String rel = Environment.DIRECTORY_DOWNLOADS + "/Huangguo/" + safe + "/";

        if (Build.VERSION.SDK_INT >= 29) {
            String[] exact = {"第" + ep + "集.mp4", "第" + ep + "集.ts"};
            for (String name : exact) {
                Uri u = queryDownload(c, rel, name);
                if (u != null) return u.toString();
            }
            // 宽松一点：DISPLAY_NAME LIKE '第N集.%'（兼容后缀不同、名字里有空格）
            try (android.database.Cursor cur = c.getContentResolver().query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME},
                    MediaStore.Downloads.RELATIVE_PATH + "=? AND "
                            + MediaStore.Downloads.DISPLAY_NAME + " LIKE ?",
                    new String[]{rel, "第" + ep + "集.%"},
                    MediaStore.Downloads._ID + " DESC")) {
                if (cur != null && cur.moveToFirst()) {
                    long id = cur.getLong(0);
                    return android.content.ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, id).toString();
                }
            } catch (Exception ignored) {
            }
        }

        // 私有目录兜底（SDK < 29 或当初走了 app 私有路径）
        File dir = new File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                "Huangguo/" + safe);
        File[] files = dir.listFiles();
        if (files != null) {
            String prefix = "第" + ep + "集";
            for (File f : files) {
                if (f.isFile() && f.getName().startsWith(prefix) && f.length() > 0) {
                    return Uri.fromFile(f).toString();
                }
            }
        }
        return null;
    }

    private static Uri queryDownload(Context c, String rel, String name) {
        try (android.database.Cursor cur = c.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.RELATIVE_PATH + "=? AND "
                        + MediaStore.Downloads.DISPLAY_NAME + "=?",
                new String[]{rel, name}, null)) {
            if (cur != null && cur.moveToFirst()) {
                return android.content.ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, cur.getLong(0));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** 缓存视频的目录描述（设置页展示用） */
    public static String downloadRootLabel() {
        return "Download/Huangguo/<剧名>/第N集.ts";
    }

    /** 文件名/目录名安全化 */
    public static String sanitize(String s) {
        if (s == null || s.trim().isEmpty()) return "未知剧集";
        String r = s.replaceAll("[\\\\/:*?\"<>|\\s\\.]+", "_").trim();
        if (r.length() > 60) r = r.substring(0, 60);
        return r.isEmpty() ? "未知剧集" : r;
    }
}
