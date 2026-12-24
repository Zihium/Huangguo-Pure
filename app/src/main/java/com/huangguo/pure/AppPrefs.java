package com.huangguo.pure;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 统一读写播放器 / 下载 / 云端同步 / 追更通知等偏好。
 * 全部存进现有 hg_client（与 Theme、Api 同一个文件），默认纯本地、不上云。
 */
public final class AppPrefs {

    public static final String SP = "hg_client";

    public static final String K_DEF_SPEED = "play_def_speed";
    public static final String K_LONG_SPEED = "play_long_speed";
    public static final String K_DBL_SEEK_SEC = "play_dbl_seek_sec";
    public static final String K_DEF_ASPECT = "play_def_aspect";
    public static final String K_AUTO_PIP = "play_auto_pip";
    public static final String K_DECODE_MODE = "play_decode_mode";
    public static final String K_FOLD_MODE = "play_fold_mode";
    public static final String K_WIFI_ONLY_DL = "dl_wifi_only";
    public static final String K_CLOUD_FAV = "sync_cloud_fav";
    public static final String K_CLOUD_HISTORY = "sync_cloud_history";
    public static final String K_CLOUD_LIKE = "sync_cloud_like";
    public static final String K_NOTIFY_FOLLOW = "notify_follow";
    public static final String K_SKIP_INTRO = "play_skip_intro_sec";

    private AppPrefs() {
    }

    public static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static float defSpeed(Context c) {
        float v = sp(c).getFloat(K_DEF_SPEED, 1.0f);
        return (v >= 0.5f && v <= 4.0f) ? v : 1.0f;
    }

    public static void setDefSpeed(Context c, float v) {
        sp(c).edit().putFloat(K_DEF_SPEED, clampSpeed(v, 1.0f)).apply();
    }

    public static float longSpeed(Context c) {
        float v = sp(c).getFloat(K_LONG_SPEED, 2.0f);
        return (v >= 1.0f && v <= 4.0f) ? v : 2.0f;
    }

    public static void setLongSpeed(Context c, float v) {
        sp(c).edit().putFloat(K_LONG_SPEED, clampSpeed(v, 2.0f)).apply();
    }

    private static float clampSpeed(float v, float fallback) {
        if (v < 0.5f || v > 4.0f) return fallback;
        return Math.round(v * 100f) / 100f;
    }

    public static int dblSeekSec(Context c) {
        int s = sp(c).getInt(K_DBL_SEEK_SEC, 5);
        return (s >= 1 && s <= 60) ? s : 5;
    }

    public static void setDblSeekSec(Context c, int sec) {
        sp(c).edit().putInt(K_DBL_SEEK_SEC, Math.max(1, Math.min(60, sec))).apply();
    }

    /** 0 自适应 / 1 铺满 / 2 16:9 / 3 4:3 */
    public static int defAspect(Context c) {
        int m = sp(c).getInt(K_DEF_ASPECT, 0);
        return m >= 0 && m <= 3 ? m : 0;
    }

    public static void setDefAspect(Context c, int m) {
        sp(c).edit().putInt(K_DEF_ASPECT, Math.max(0, Math.min(3, m))).apply();
    }

    public static boolean autoPip(Context c) {
        return sp(c).getBoolean(K_AUTO_PIP, false);
    }

    public static void setAutoPip(Context c, boolean on) {
        sp(c).edit().putBoolean(K_AUTO_PIP, on).apply();
    }

    /** 0 硬解优先（推荐）/ 1 仅硬件解码 / 2 软件解码兼容模式 */
    public static int decodeMode(Context c) {
        int m = sp(c).getInt(K_DECODE_MODE, 0);
        return m >= 0 && m <= 2 ? m : 0;
    }

    public static void setDecodeMode(Context c, int m) {
        sp(c).edit().putInt(K_DECODE_MODE, Math.max(0, Math.min(2, m))).apply();
    }

    /** 0 自动检测 / 1 强制笔记本半折版式 / 2 关闭 */
    public static int foldMode(Context c) {
        int m = sp(c).getInt(K_FOLD_MODE, 0);
        return m >= 0 && m <= 2 ? m : 0;
    }

    public static void setFoldMode(Context c, int m) {
        sp(c).edit().putInt(K_FOLD_MODE, Math.max(0, Math.min(2, m))).apply();
    }

    public static boolean wifiOnlyDl(Context c) {
        return sp(c).getBoolean(K_WIFI_ONLY_DL, false);
    }

    public static void setWifiOnlyDl(Context c, boolean on) {
        sp(c).edit().putBoolean(K_WIFI_ONLY_DL, on).apply();
    }

    public static boolean cloudFav(Context c) {
        return sp(c).getBoolean(K_CLOUD_FAV, false);
    }

    public static void setCloudFav(Context c, boolean on) {
        sp(c).edit().putBoolean(K_CLOUD_FAV, on).apply();
    }

    public static boolean cloudHistory(Context c) {
        return sp(c).getBoolean(K_CLOUD_HISTORY, false);
    }

    public static void setCloudHistory(Context c, boolean on) {
        sp(c).edit().putBoolean(K_CLOUD_HISTORY, on).apply();
    }

    public static boolean cloudLike(Context c) {
        return sp(c).getBoolean(K_CLOUD_LIKE, false);
    }

    public static void setCloudLike(Context c, boolean on) {
        sp(c).edit().putBoolean(K_CLOUD_LIKE, on).apply();
    }

    public static boolean notifyFollow(Context c) {
        return sp(c).getBoolean(K_NOTIFY_FOLLOW, false);
    }

    public static void setNotifyFollow(Context c, boolean on) {
        sp(c).edit().putBoolean(K_NOTIFY_FOLLOW, on).apply();
    }
}
