package com.huangguo.pure;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 追更定时闹钟接收器：goAsync 等后台检查发完通知再结束，保证系统不提前回收进程 */
public final class FollowCheckReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        final PendingResult pr = goAsync();
        final Context app = context.getApplicationContext();
        try {
            FollowNotifier.checkNow(app, false, () -> {
                FollowNotifier.scheduleDaily(app);
                pr.finish();
            });
        } catch (Throwable t) {
            pr.finish();
        }
    }
}
