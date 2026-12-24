package com.huangguo.pure;

import android.os.Handler;
import android.os.Looper;

/**
 * 投屏会话：持有当前设备，定时从电视拉播放状态 / 进度 / 音量，回调给界面。
 *
 * 界面只需要实现 {@link Listener}，就能把手机做成遥控器：播放暂停、拖进度、
 * 调音量都走这里发指令；电视那边被人用遥控器改了状态，下一个轮询就会同步回来。
 */
public final class CastSession {

    public interface Listener {
        /**
         * @param connected 连得上设备
         * @param state     PLAYING / PAUSED_PLAYBACK / STOPPED / 空
         * @param posSec    当前进度秒
         * @param durSec    总时长秒
         * @param volume    音量 0–100，-1 表示这台设备不支持音量控制
         */
        void onCastState(boolean connected, String state, long posSec, long durSec, int volume);

        /** 连续多次拿不到状态：多半是电视关机 / 换网了 */
        void onCastLost(String deviceName);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static Dlna.Device device;
    private static String title = "";
    private static String lastState = "";
    private static long lastPos = 0L;
    private static long lastDur = 0L;
    private static int lastVol = -1;
    private static boolean running = false;
    private static Thread poller;
    private static Listener listener;

    private CastSession() {
    }

    public static synchronized void setListener(Listener l) {
        listener = l;
    }

    public static synchronized boolean isCasting() {
        return running;
    }

    public static synchronized Dlna.Device device() {
        return device;
    }

    public static synchronized String title() {
        return title;
    }

    public static synchronized String deviceName() {
        return device == null ? "" : device.label();
    }

    public static synchronized boolean hasVolume() {
        return device != null && device.renderingUrl != null
                && !device.renderingUrl.isEmpty() && lastVol >= 0;
    }

    /** 开始投屏：推地址 → 播 → 启动轮询。切集复用时保留当前音量，不重置回 35 */
    public static void start(final Dlna.Device dev, final String url, final String name) {
        start(dev, url, name, "application/vnd.apple.mpegurl");
    }

    public static void start(final Dlna.Device dev, final String url, final String name,
                             final String mime) {
        final int keepVol = lastVol;
        device = dev;
        title = name == null ? "" : name;
        lastState = "";
        lastPos = 0L;
        lastDur = 0L;
        lastVol = keepVol;
        running = true;
        startPolling();
        new Thread(() -> {
            try {
                boolean ok = Dlna.setUri(dev, url, title, mime);
                Thread.sleep(400);
                if (!ok) {
                    fail("电视不接受这个地址");
                    return;
                }
                Dlna.play(dev);
                // 第一次投才把音量拨到 35；切集/重连沿用电视当前音量
                if (keepVol < 0) Dlna.setVolume(dev, 35);
            } catch (Throwable t) {
                fail("投屏失败：" + t.getClass().getSimpleName());
            }
        }, "cast-start").start();
    }

    private static void fail(String msg) {
        if (listener != null) {
            final String m = msg;
            MAIN.post(() -> {
                if (listener != null) listener.onCastLost(m);
            });
        }
    }

    private static void startPolling() {
        if (poller != null) return;
        poller = new Thread(() -> {
            int miss = 0;
            int tick = 0;
            while (running) {
                try {
                    Thread.sleep(1500);
                    if (!running) break;
                    String st = Dlna.transportState(device);
                    long[] pos = Dlna.position(device);
                    if (st == null || st.isEmpty()) {
                        miss++;
                        if (miss >= 3) {
                            running = false;
                            final String name = deviceName();
                            MAIN.post(() -> {
                                if (listener != null) listener.onCastLost(name);
                            });
                            break;
                        }
                        continue;
                    }
                    miss = 0;
                    if (pos != null) {
                        lastPos = pos[0];
                        if (pos[1] > 0) lastDur = pos[1];
                    }
                    lastState = st;
                    if (tick++ % 4 == 0) {
                        int v = Dlna.volume(device);
                        if (v >= 0) lastVol = v;
                    }
                    final boolean connected = true;
                    final String s = lastState;
                    final long p = lastPos;
                    final long d = lastDur;
                    final int v = lastVol;
                    MAIN.post(() -> {
                        if (listener != null) listener.onCastState(connected, s, p, d, v);
                    });
                } catch (InterruptedException ie) {
                    break;
                } catch (Throwable t) {
                    miss++;
                    if (miss >= 3) {
                        running = false;
                        final String name = deviceName();
                        MAIN.post(() -> {
                            if (listener != null) listener.onCastLost(name);
                        });
                        break;
                    }
                }
            }
            poller = null;
        }, "cast-poll");
        poller.start();
    }

    /** 停止投屏：给电视发 Stop 并清 URI，它一般会退回主页/待机 */
    public static synchronized void stop() {
        LanCastServer.stopGlobal();
        final Dlna.Device dev = device;
        running = false;
        device = null;
        lastState = "";
        lastPos = 0L;
        lastDur = 0L;
        lastVol = -1;
        if (poller != null) {
            poller.interrupt();
            poller = null;
        }
        if (dev != null) Dlna.shutdown(dev);
    }

    public static void toggle() {
        Dlna.Device d = device;
        if (d == null) return;
        final boolean wasPlaying = Dlna.PLAYING.equals(lastState);
        // 先按「已经切了」更新界面：轮询要 1.5 秒才回来，不乐观更新的话
        // 点完暂停键一两秒内看不出任何反应，会以为按钮坏了
        lastState = wasPlaying ? Dlna.PAUSED : Dlna.PLAYING;
        notifyState();
        new Thread(() -> {
            if (wasPlaying) Dlna.pause(d);
            else Dlna.play(d);
        }, "cast-toggle").start();
    }

    public static void seekTo(final long sec) {
        final Dlna.Device d = device;
        if (d == null) return;
        lastPos = sec;
        notifyState();
        new Thread(() -> Dlna.seek(d, sec), "cast-seek").start();
    }

    public static void volumeUp() {
        final Dlna.Device d = device;
        if (d == null) return;
        final int base = lastVol < 0 ? 30 : lastVol;
        final int target = Math.min(100, base + 10);
        lastVol = target;
        notifyState();
        new Thread(() -> Dlna.setVolume(d, target), "cast-vol").start();
    }

    public static void volumeDown() {
        final Dlna.Device d = device;
        if (d == null) return;
        final int base = lastVol < 0 ? 30 : lastVol;
        final int target = Math.max(0, base - 10);
        lastVol = target;
        notifyState();
        new Thread(() -> Dlna.setVolume(d, target), "cast-vol").start();
    }

    /** 把当前缓存的状态推给界面（乐观更新用，不必等下一轮轮询） */
    private static void notifyState() {
        final String s = lastState;
        final long p = lastPos;
        final long d = lastDur;
        final int v = lastVol;
        MAIN.post(() -> {
            if (listener != null) listener.onCastState(true, s, p, d, v);
        });
    }

    public static synchronized String stateText() {
        if (!running) return "";
        if (Dlna.PLAYING.equals(lastState)) return "播放中";
        if (Dlna.PAUSED.equals(lastState)) return "已暂停";
        if (Dlna.STOPPED.equals(lastState)) return "已停止";
        return lastState.isEmpty() ? "连接中" : lastState;
    }

    public static synchronized boolean playing() {
        return Dlna.PLAYING.equals(lastState);
    }

    public static synchronized long positionSec() {
        return lastPos;
    }

    public static synchronized long durationSec() {
        return lastDur;
    }

    public static synchronized int volume() {
        return lastVol;
    }
}
