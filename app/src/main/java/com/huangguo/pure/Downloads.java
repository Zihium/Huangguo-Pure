package com.huangguo.pure;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 下载任务总表：HlsDownloader 往里写字节进度，通知栏与「我的-离线缓存」都从这里读。
 *
 * 一个任务 = 某部剧的某一集。key 用 videoId:ep，重下会覆盖同一条。
 * 通知栏每条任务一条进度通知，完成后变成可点击「已缓存」通知。
 */
public final class Downloads {

    public static final int RUNNING = 0;
    public static final int DONE = 1;
    public static final int FAILED = 2;
    public static final int CANCELLED = 3;

    /** 单个下载任务 */
    public static class Task {
        public long videoId;
        public int ep;
        public String title = "";
        public String cover = "";
        public String series = "";
        public String fileName = "";
        public int epCount;
        public int state = RUNNING;

        /** 已写入的字节数 */
        public volatile long bytes;
        /** 预计总字节（按分片平均大小推算，跑完等于真实大小） */
        public volatile long total;
        /** 最近一次测速：字节/秒 */
        public volatile long speed;
        public volatile int segDone;
        public volatile int segTotal;
        public volatile String note = "";
        public volatile boolean cancelRequested;

        public long startedAt = System.currentTimeMillis();
        long lastNotifyAt = 0L;
        long lastSpeedAt = 0L;

        public String key() {
            return Downloads.key(videoId, ep);
        }

        public int percent() {
            if (total > 0) {
                return (int) Math.max(0, Math.min(100, bytes * 100 / total));
            }
            if (segTotal > 0) {
                return (int) Math.max(0, Math.min(100, segDone * 100 / segTotal));
            }
            return 0;
        }

        public String sizeText() {
            if (total > 0) return fmtBytes(bytes) + " / " + fmtBytes(total);
            return fmtBytes(bytes);
        }

        public String speedText() {
            return fmtBytes(speed) + "/s";
        }

        /** 「第 3 集 · 12.4 MB / 56.8 MB · 1.8 MB/s」 */
        public String line() {
            StringBuilder sb = new StringBuilder();
            sb.append("第 ").append(ep).append(" 集");
            if (state == RUNNING) {
                sb.append("  ·  ").append(sizeText());
                if (speed > 0) sb.append("  ·  ").append(speedText());
                if (!note.isEmpty()) sb.append("  ·  ").append(note);
            } else if (state == DONE) {
                sb.append("  ·  已缓存 ").append(fmtBytes(total > 0 ? total : bytes));
            } else if (state == FAILED) {
                sb.append("  ·  失败").append(note.isEmpty() ? "" : "：" + note);
            } else if (state == CANCELLED) {
                sb.append("  ·  已取消");
            }
            return sb.toString();
        }
    }

    private static final ConcurrentHashMap<String, Task> TASKS = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private static final String CHANNEL = "hg_download";
    private static final int CHANNEL_ID_BASE = 4100;

    private Downloads() {
    }

    // ---------------------------------------------------------------- 任务存取

    public static String key(long videoId, int ep) {
        return videoId + ":" + ep;
    }

    public static Task get(long videoId, int ep) {
        return TASKS.get(key(videoId, ep));
    }

    /** 正在下载 / 刚完成还没被清理的任务 */
    public static List<Task> active() {
        List<Task> out = new ArrayList<>();
        for (Task t : TASKS.values()) {
            if (t.state == RUNNING) out.add(t);
        }
        return out;
    }

    public static List<Task> snapshot() {
        return new ArrayList<>(TASKS.values());
    }

    public static boolean isRunning(long videoId, int ep) {
        Task t = get(videoId, ep);
        return t != null && t.state == RUNNING;
    }

    public static void addListener(Runnable r) {
        if (r != null && !LISTENERS.contains(r)) LISTENERS.add(r);
    }

    public static void removeListener(Runnable r) {
        LISTENERS.remove(r);
    }

    static void changed() {
        for (Runnable r : LISTENERS) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    public static Task begin(Context ctx, long videoId, int ep, String series, String fileName,
                             int epCount, String title, String cover) {
        Task t = new Task();
        t.videoId = videoId;
        t.ep = ep;
        t.series = series == null ? "" : series;
        t.fileName = fileName == null ? "" : fileName;
        t.epCount = epCount;
        t.title = title == null || title.isEmpty() ? t.series : title;
        t.cover = cover == null ? "" : cover;
        Task old = TASKS.put(key(videoId, ep), t);
        if (old != null) cancelNotification(ctx, old);
        changed();
        return t;
    }

    public static void cancel(Context ctx, long videoId, int ep) {
        Task t = get(videoId, ep);
        if (t == null || t.state != RUNNING) return;
        t.cancelRequested = true;
        t.note = "正在取消…";
        changed();
        post(ctx, t, true);
    }

    /** 字节进度：HlsDownloader 每落一个分片调一次 */
    public static void progress(Context ctx, Task t, long bytes, long total, int segDone,
                                int segTotal, String note) {
        if (t == null || t.state != RUNNING) return;
        long now = System.currentTimeMillis();
        long dt = now - (t.lastSpeedAt > 0 ? t.lastSpeedAt : t.startedAt);
        if (dt >= 250 && bytes > t.bytes) {
            long inst = (bytes - t.bytes) * 1000L / dt;
            // 指数平滑，避免速度数字乱跳
            t.speed = t.speed <= 0 ? inst : (t.speed * 2 + inst) / 3;
            t.lastSpeedAt = now;
        }
        t.bytes = bytes;
        if (total > 0) t.total = total;
        t.segDone = segDone;
        t.segTotal = segTotal;
        if (note != null) t.note = note;
        changed();
        if (now - t.lastNotifyAt >= 400L) {
            t.lastNotifyAt = now;
            post(ctx, t, false);
        }
    }

    public static void finish(Context ctx, Task t, long size) {
        if (t == null) return;
        t.state = DONE;
        if (size > 0) t.total = size;
        t.bytes = Math.max(t.bytes, size);
        t.speed = 0;
        t.note = "";
        changed();
        post(ctx, t, true);
    }

    public static void fail(Context ctx, Task t, String msg) {
        if (t == null) return;
        if (t.cancelRequested) {
            cancel(ctx, t);
            return;
        }
        t.state = FAILED;
        t.speed = 0;
        t.note = msg == null ? "" : msg;
        changed();
        post(ctx, t, true);
    }

    static void cancel(Context ctx, Task t) {
        t.state = CANCELLED;
        t.speed = 0;
        t.note = "";
        changed();
        post(ctx, t, true);
    }

    // ---------------------------------------------------------------- 通知

    public static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = nm.getNotificationChannel(CHANNEL);
        if (ch != null) return;
        ch = new NotificationChannel(CHANNEL, "离线缓存", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("下载剧集时的进度通知");
        ch.setShowBadge(false);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    /** Android 13+ 通知要用户授权；没权限就直接跳过通知，下载照常 */
    public static boolean canNotify(Context c) {
        if (Build.VERSION.SDK_INT < 33) return true;
        return ContextCompat.checkSelfPermission(c, "android.permission.POST_NOTIFICATIONS")
                == PackageManager.PERMISSION_GRANTED;
    }

    public static void requestPermission(Activity a) {
        if (Build.VERSION.SDK_INT < 33 || a == null) return;
        if (canNotify(a)) return;
        try {
            a.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 4100);
        } catch (Throwable ignored) {
        }
    }

    static void post(Context c, Task t, boolean finalState) {
        if (c == null || t == null) return;
        if (!canNotify(c)) return;
        ensureChannel(c);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        int id = notifyId(t);

        String title;
        String text;
        if (t.state == RUNNING) {
            title = "正在缓存 · " + (t.title.isEmpty() ? t.series : t.title);
            text = t.line();
        } else if (t.state == DONE) {
            title = "已缓存 · " + (t.title.isEmpty() ? t.series : t.title);
            text = t.line();
        } else if (t.state == FAILED) {
            title = "缓存失败 · " + (t.title.isEmpty() ? t.series : t.title);
            text = t.line();
        } else {
            title = "已取消 · " + (t.title.isEmpty() ? t.series : t.title);
            text = t.line();
        }

        NotificationCompat.Builder b = new NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(true)
                .setOngoing(t.state == RUNNING)
                .setShowWhen(false)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC);

        if (t.state == RUNNING) {
            b.setProgress(100, t.percent(), t.total <= 0);
            if (t.percent() > 0) b.setSubText(t.percent() + "%");
        } else if (t.state == DONE) {
            b.setContentIntent(openIntent(c, t));
            b.setAutoCancel(true);
        } else {
            b.setAutoCancel(true);
        }

        try {
            Notification n = b.build();
            nm.notify(id, n);
        } catch (Throwable ignored) {
        }
    }

    private static PendingIntent openIntent(Context c, Task t) {
        Intent i = PlayerActivity.buildIntent(c, t.videoId, t.title, t.ep);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(c, (int) (t.videoId * 100 + t.ep), i, flags);
    }

    static void cancelNotification(Context c, Task t) {
        if (c == null || t == null) return;
        try {
            NotificationManager nm =
                    (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(notifyId(t));
        } catch (Throwable ignored) {
        }
    }

    private static int notifyId(Task t) {
        return CHANNEL_ID_BASE + (int) (Math.abs(t.videoId * 131L + t.ep) % 800);
    }

    // ---------------------------------------------------------------- 格式化

    public static String fmtBytes(long b) {
        if (b <= 0) return "0 B";
        if (b < 1024) return b + " B";
        double kb = b / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }
}
