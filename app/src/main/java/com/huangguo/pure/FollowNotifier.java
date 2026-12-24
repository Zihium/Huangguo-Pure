package com.huangguo.pure;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 收藏剧「更新 / 完结」主动通知：AlarmManager 每日窗口 + 回前台节流检查，发系统通知直达未看集 */
public final class FollowNotifier {

    public static final String ACTION_CHECK = "com.huangguo.pure.action.FOLLOW_CHECK";
    private static final String CHANNEL = "hg_follow";
    private static final String GROUP = "hg_follow_group";
    private static final int SUMMARY_ID = 4199;
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private FollowNotifier() {
    }

    public static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL, "追更与完结",
                    NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("收藏的剧集有新集更新或完结时通知");
            nm.createNotificationChannel(ch);
        } catch (Throwable ignored) {
        }
    }

    private static PendingIntent alarmPi(Context c) {
        Intent i = new Intent(c, FollowCheckReceiver.class).setAction(ACTION_CHECK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(c, 7701, i, flags);
    }

    /** 每天 20:00 附近的非精确重复窗口（不需精确闹钟权限） */
    public static void scheduleDaily(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            am.cancel(alarmPi(c));
            am.setInexactRepeating(AlarmManager.RTC, next20pm(), AlarmManager.INTERVAL_DAY,
                    alarmPi(c));
        } catch (Throwable ignored) {
        }
    }

    public static void cancelDaily(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(alarmPi(c));
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(SUMMARY_ID);
        } catch (Throwable ignored) {
        }
    }

    private static long next20pm() {
        Calendar cal = Calendar.getInstance();
        long now = System.currentTimeMillis();
        cal.set(Calendar.HOUR_OF_DAY, 20);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= now) cal.add(Calendar.DAY_OF_MONTH, 1);
        return cal.getTimeInMillis();
    }

    /** 回前台调用：距上次检查超过 8 小时才跑 */
    public static void maybeCheckDaily(Context c) {
        if (!AppPrefs.notifyFollow(c)) return;
        long last = AppPrefs.sp(c).getLong("last_follow_check", 0L);
        if (System.currentTimeMillis() - last < 8L * 3600_000L) return;
        checkNow(c, false, null);
    }

    public static void checkNow(final Context ctx, boolean force, final Runnable onDone) {
        final Context app = ctx.getApplicationContext();
        if (!AppPrefs.notifyFollow(app) && !force) {
            if (onDone != null) onDone.run();
            return;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            if (onDone != null) onDone.run();
            return;
        }
        AppPrefs.sp(app).edit().putLong("last_follow_check", System.currentTimeMillis()).apply();

        final List<Models.Video> favs = new ArrayList<>();
        for (Object o : Store.get(app).favorites()) {
            if (o instanceof Models.Video) favs.add((Models.Video) o);
            if (favs.size() >= 30) break;
        }
        if (favs.isEmpty()) {
            RUNNING.set(false);
            if (onDone != null) onDone.run();
            return;
        }

        Thread t = new Thread(() -> {
            try {
                final List<Models.Video> latest = java.util.Collections.synchronizedList(
                        new ArrayList<>());
                final CountDownLatch latch = new CountDownLatch(favs.size());
                for (final Models.Video f : favs) {
                    try {
                        Api.detail(f.id, new Api.Cb<Models.Detail>() {
                            @Override
                            public void ok(Models.Detail d) {
                                try {
                                    if (d != null && d.info != null) latest.add(d.info);
                                } finally {
                                    latch.countDown();
                                }
                            }

                            @Override
                            public void err(String msg) {
                                latch.countDown();
                            }
                        });
                    } catch (Throwable ex) {
                        latch.countDown();
                    }
                }
                latch.await(20, TimeUnit.SECONDS);
                notifyUpdates(app, favs, latest);
            } catch (Throwable ignored) {
            } finally {
                RUNNING.set(false);
                if (onDone != null) {
                    try {
                        onDone.run();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "follow-check");
        t.start();
    }

    private static void notifyUpdates(Context app, List<Models.Video> base, List<Models.Video> latest) {
        Store st = Store.get(app);
        List<Notification> out = new ArrayList<>();
        List<String> titles = new ArrayList<>();

        for (Models.Video info : latest) {
            Models.Video fav = null;
            for (Models.Video b : base) {
                if (b.id == info.id) {
                    fav = b;
                    break;
                }
            }
            if (fav == null || info.epCount <= 0) continue;
            long[] ns = st.followNotified(info.id);
            long notifiedEp = ns != null ? ns[0] : Math.max(0, fav.seenEp);
            boolean finNotified = ns != null && ns[1] == 1;

            int targetEp = Math.max(1, Math.max(fav.seenEp, (int) notifiedEp) + 1);
            boolean hasUpdate = info.epCount > notifiedEp && info.epCount > fav.seenEp;
            boolean justFinished = info.finished && !finNotified
                    && info.epCount > Math.max(fav.seenEp, (int) notifiedEp);

            String title;
            String text;
            int openEp = targetEp <= info.epCount ? targetEp : info.epCount;
            if (justFinished) {
                title = "已完结 · " + safeTitle(info, fav);
                text = "全 " + info.epCount + " 集完结，可一次刷完 · 点我从第 "
                        + Math.max(1, openEp) + " 集看";
            } else if (hasUpdate) {
                title = "追更提醒 · " + safeTitle(info, fav);
                text = "更新至 " + info.epCount + " 集（你看到第 " + fav.seenEp
                        + " 集）· 点我接着看";
            } else {
                st.setFollowNotified(info.id, Math.max(notifiedEp, info.epCount), finNotified || info.finished);
                st.refreshFavoriteEpCount(info.id, info.epCount, false);
                continue;
            }

            st.setFollowNotified(info.id, Math.max(notifiedEp, info.epCount), finNotified || info.finished);
            st.refreshFavoriteEpCount(info.id, info.epCount, false);

            if (!Downloads.canNotify(app)) continue;
            ensureChannel(app);
            Notification n = buildOne(app, info.id, title, text, openEp, out.size() < 6);
            if (n != null) {
                out.add(n);
                titles.add(safeTitle(info, fav));
            }
        }

        if (out.isEmpty()) return;
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        try {
            if (out.size() == 1) {
                nm.notify((int) (Math.abs(titles.hashCode()) % 900) + 4300, out.get(0));
            } else {
                int posted = 0;
                for (int i = 0; i < Math.min(6, out.size()); i++) {
                    nm.notify(4300 + i, out.get(i));
                    posted++;
                }
                Notification summary = buildSummary(app, out.size(), titles);
                if (summary != null) nm.notify(SUMMARY_ID, summary);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String safeTitle(Models.Video info, Models.Video fav) {
        String t = info.title != null && !info.title.isEmpty() ? info.title : fav.title;
        return t == null || t.isEmpty() ? "收藏剧集" : t;
    }

    private static Notification buildOne(Context app, long vid, String title, String text,
                                         int ep, boolean groupable) {
        try {
            Intent it = new Intent(app, DetailActivity.class);
            it.putExtra("id", vid);
            it.putExtra("ep", ep);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(app, (int) (vid % 90000), it, flags);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(app, CHANNEL) : new Notification.Builder(app);
            b.setSmallIcon(R.drawable.ic_star)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setWhen(System.currentTimeMillis());
            if (groupable) b.setGroup(GROUP);
            return b.build();
        } catch (Throwable t) {
            return null;
        }
    }

    private static Notification buildSummary(Context app, int count, List<String> names) {
        try {
            Intent it = new Intent(app, DetailActivity.class);
            // 点开汇总：进主壳我的页（直接选「我的」tab 不易跨栈，给主界面即可）
            it = new Intent(app, MainActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(app, 7799, it, flags);
            String first = names.isEmpty() ? "" : names.get(0);
            String text = count == 1 ? first : first + " 等 " + count + " 部收藏剧有新动态";
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(app, CHANNEL) : new Notification.Builder(app);
            return b.setSmallIcon(R.drawable.ic_star)
                    .setContentTitle("追更与完结汇总")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setGroup(GROUP)
                    .setGroupSummary(true)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
        } catch (Throwable t) {
            return null;
        }
    }
}
