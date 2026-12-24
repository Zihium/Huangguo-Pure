package com.huangguo.pure;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * HLS 离线下载前台服务：进程不会被后台清理随便杀掉，通知栏常驻汇总进度。
 * 回调通过静态表按任务 key 关联（同进程内回调给发起页面；进程重启后仍继续下载并写本地库）。
 */
public final class HlsDownloadService extends Service {

    private static final String EXTRA_KEY = "job_key";
    private static final int SUMMARY_ID = 4188;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "hg-hls-worker");
        return t;
    });

    private static final class Job {
        String key;
        String url, series, fileName, title, cover;
        int epCount;
        long videoId;
        int ep;
        HlsDownloader.Cb cb;
    }

    private static final Map<String, Job> JOBS = new ConcurrentHashMap<>();
    private static final Set<String> SUBMITTED = ConcurrentHashMap.newKeySet();

    public static void enqueue(Context ctx, String url, String series, String fileName,
                               long videoId, int ep, int epCount, String title, String cover,
                               HlsDownloader.Cb cb) {
        final Context app = ctx.getApplicationContext();
        Job j = new Job();
        j.key = (videoId > 0 && ep > 0) ? (videoId + ":" + ep)
                : ("u" + Integer.toHexString((url + "|" + series + "|" + fileName).hashCode()));
        j.url = url;
        j.series = series == null ? "" : series;
        j.fileName = fileName == null ? "video" : fileName;
        j.videoId = videoId;
        j.ep = ep;
        j.epCount = epCount;
        j.title = title == null ? "" : title;
        j.cover = cover == null ? "" : cover;
        j.cb = cb;
        Downloads.Task existing = (videoId > 0 && ep > 0) ? Downloads.get(videoId, ep) : null;
        if (videoId > 0 && ep > 0 && (existing == null || existing.state != Downloads.RUNNING)) {
            Downloads.begin(app, videoId, ep, j.series, j.fileName, epCount, j.title, j.cover);
        }
        JOBS.put(j.key, j);
        try {
            Intent it = new Intent(app, HlsDownloadService.class).putExtra(EXTRA_KEY, j.key);
            if (android.os.Build.VERSION.SDK_INT >= 26) app.startForegroundService(it);
            else app.startService(it);
        } catch (Throwable t) {
            // 极端后台限制下兜底直接跑线程，保证下载不丢
            submitFallback(app, j.key);
        }
    }

    public HlsDownloadService() {
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Downloads.ensureChannel(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        promoteForeground();
        final String key = intent != null ? intent.getStringExtra(EXTRA_KEY) : null;
        if (key != null && SUBMITTED.add(key)) {
            EXEC.execute(() -> {
                try {
                    runOne(key);
                } finally {
                    SUBMITTED.remove(key);
                    maybeIdleStop();
                }
            });
        } else if (key != null && JOBS.containsKey(key)) {
            // 已在队列中，防止意外重复启动
            maybeIdleStop();
        }
        return START_REDELIVER_INTENT;
    }

    private static void submitFallback(Context app, String key) {
        if (!SUBMITTED.add(key)) return;
        EXEC.execute(() -> {
            try {
                runOneStatic(app, key);
            } finally {
                SUBMITTED.remove(key);
            }
        });
    }

    private void runOne(String key) {
        runOneStatic(getApplicationContext(), key);
        promoteForeground();
    }

    private static void runOneStatic(Context app, String key) {
        Job j = JOBS.get(key);
        if (j == null) return;
        Downloads.Task task = (j.videoId > 0 && j.ep > 0)
                ? Downloads.get(j.videoId, j.ep) : null;
        if (task != null && task.cancelRequested) {
            JOBS.remove(key, j);
            return;
        }
        String jobKey = j.key;
        try {
            String path = HlsDownloader.runJob(app, j.url, j.series, j.fileName, task, j.cb != null
                    ? j.cb : noopCb());
            long size = MediaSave.sizeOf(app, path);
            if (size <= 0 && path != null && !path.contains("://")) {
                size = new java.io.File(path).length();
            }
            if (task != null) Downloads.finish(app, task, size);
            // 成功后清理分片缓存目录
            HlsDownloader.cleanupJobDir(app, j.url, jobKey);
            final HlsDownloader.Cb cb = j.cb;
            final long sz = size;
            MAIN.post(() -> {
                if (cb != null) {
                    try {
                        cb.onDone(path, sz);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable e) {
            String msg = e.getMessage() != null && !e.getMessage().isEmpty()
                    ? e.getMessage() : (e.getClass().getSimpleName());
            if (task != null) Downloads.fail(app, task, msg);
            final HlsDownloader.Cb cb = j.cb;
            final String m = msg;
            MAIN.post(() -> {
                if (cb != null) {
                    try {
                        cb.onErr(m);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } finally {
            JOBS.remove(key, j);
        }
    }

    private static HlsDownloader.Cb noopCb() {
        return new HlsDownloader.Cb() {
            @Override
            public void onProgress(int done, int total, String note) {
            }

            @Override
            public void onBytes(long bytes, long total, int segDone, int segTotal, String note) {
            }

            @Override
            public void onDone(String uri, long size) {
            }

            @Override
            public void onErr(String msg) {
            }
        };
    }

    private synchronized void maybeIdleStop() {
        if (JOBS.isEmpty() && SUBMITTED.isEmpty()) {
            try {
                stopForeground(true);
            } catch (Throwable ignored) {
            }
            stopSelf();
        } else {
            promoteForeground();
        }
    }

    private void promoteForeground() {
        try {
            Notification n = buildSummary();
            startForeground(SUMMARY_ID, n);
        } catch (Throwable ignored) {
        }
    }

    private Notification buildSummary() {
        int running = Downloads.active().size();
        String title = running > 1 ? ("正在缓存 " + running + " 个视频任务") : "正在缓存剧集";
        Notification.Builder b = android.os.Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "hg_download")
                : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_download)
                .setContentTitle(title)
                .setContentText("正在后台下载分片，可在「我的 - 离线缓存」查看进度")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    @Override
    public void onDestroy() {
        // 服务被系统回收时若队列已空则清理汇总通知；仍有任务交给 START_REDELIVER_INTENT 恢复
        try {
            if (JOBS.isEmpty()) stopForeground(true);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
