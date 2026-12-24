package com.huangguo.pure;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 缓存体检：把应用自己的目录按住上限收干净，避免装久了体积一路涨。
 *
 * 管三样东西：
 *   1. 下载中断留下的临时分片（cacheDir/hg_dl_*.ts、hg_out_*.ts）—— 超过 6 小时直接删；
 *   2. content:// 转 file:// 播放用的副本（cacheDir/local_play）—— 总量超过 1.5G 从最旧删；
 *   3. cacheDir / codeCache 里的杂项 —— 超过 7 天没动过的删掉。
 *
 * 不碰 Download/Huangguo 里用户下好的剧，那部分由「离线缓存」自己管。
 */
public final class CacheJanitor {

    /** 播放副本总量上限 */
    private static final long LOCAL_PLAY_MAX = 1536L * 1024 * 1024;
    /** 下载临时分片保留时长 */
    private static final long TMP_MAX_AGE = 6L * 3600_000L;
    /** 杂项缓存保留时长 */
    private static final long MISC_MAX_AGE = 7L * 24 * 3600_000L;

    private CacheJanitor() {
    }

    /** 启动时跑一次（主线程外），日常靠 MainActivity 每日一次兜底 */
    public static void sweep(Context c) {
        if (c == null) return;
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                cleanDownloadTemp(app);
                trimLocalPlay(app);
                cleanStaleMisc(app);
            } catch (Throwable ignored) {
                // 清理失败不影响使用
            }
        }, "cache-janitor").start();
    }

    /** 下载中断留下的分片：按修改时间清 */
    private static void cleanDownloadTemp(Context c) {
        File dir = c.getCacheDir();
        File[] files = dir.listFiles();
        if (files == null) return;
        long now = System.currentTimeMillis();
        for (File f : files) {
            if (!f.isFile()) continue;
            String n = f.getName();
            if (!n.startsWith("hg_dl_") && !n.startsWith("hg_out_")) continue;
            if (now - f.lastModified() > TMP_MAX_AGE) f.delete();
        }
        // 分片断点缓存目录：48 小时没再写入才整体删除（中途取消的可恢复，长期遗留的不占空间）
        for (File d : files) {
            if (d.isDirectory() && d.getName().startsWith("hg_dl_job_")
                    && now - d.lastModified() > 48L * 3600_000L) {
                deleteTree(d);
            }
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] ch = f.listFiles();
            if (ch != null) for (File c : ch) deleteTree(c);
        }
        f.delete();
    }

    /** 播放副本按 LRU 收到上限 */
    private static void trimLocalPlay(Context c) {
        File dir = new File(c.getCacheDir(), "local_play");
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return;
        long total = 0L;
        List<File> all = new ArrayList<>();
        for (File f : files) {
            if (!f.isFile()) continue;
            total += f.length();
            all.add(f);
        }
        if (total <= LOCAL_PLAY_MAX) return;
        Collections.sort(all, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        for (File f : all) {
            if (total <= LOCAL_PLAY_MAX) break;
            long len = f.length();
            if (f.delete()) total -= len;
        }
    }

    /** 一周没动过的杂项缓存 */
    private static void cleanStaleMisc(Context c) {
        sweepDir(c.getCacheDir(), System.currentTimeMillis());
        sweepDir(c.getCodeCacheDir(), System.currentTimeMillis());
    }

    private static void sweepDir(File dir, long now) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            // 媒体缓存与播放副本由各自的策略管，这里跳过
            if (f.isDirectory()) {
                if ("local_play".equals(n) || "media_cache".equals(n)
                        || "img".equals(n) || "image_cache".equals(n)) {
                    continue;
                }
                continue;
            }
            if (now - f.lastModified() > MISC_MAX_AGE) f.delete();
        }
    }

    /** 给设置页展示当前缓存占用 */
    public static long cacheSize(Context c) {
        long[] sum = {0L};
        addDir(new File(c.getCacheDir(), "local_play"), sum);
        addDir(new File(c.getCacheDir(), "media_cache"), sum);
        addDir(new File(c.getCacheDir(), "img"), sum);
        return sum[0];
    }

    private static void addDir(File dir, long[] sum) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) addDir(f, sum);
            else sum[0] += f.length();
        }
    }
}
