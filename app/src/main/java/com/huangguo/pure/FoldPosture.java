package com.huangguo.pure;

import android.app.Activity;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.Display;

import androidx.window.layout.DisplayFeature;
import androidx.window.layout.FoldingFeature;
import androidx.window.layout.WindowInfoTracker;
import androidx.window.layout.WindowLayoutInfo;

import java.util.List;

/**
 * 半折笔记本姿态检测：
 *  1. 优先 androidx.window WindowInfoTracker.getCurrentWindowLayoutInfo 同步读取 FoldingFeature（HALF_OPENED + 水平转轴）；
 *  2. 设备未通过 Jetpack Window 暴露铰链角时，回退 TYPE_HINGE_ANGLE（type=36）传感器角度区间判断；
 *  3. 支持设置/播放器手动「自动 / 强制开启 / 关闭」覆盖，方便不同 ROM 与调试。
 */
public final class FoldPosture {

    public static final class State {
        public final boolean laptop;
        public final int splitY;
        public final String source;

        State(boolean laptop, int splitY, String source) {
            this.laptop = laptop;
            this.splitY = splitY;
            this.source = source;
        }
    }

    /** Android Sensor.TYPE_HINGE_ANGLE 常量值为 36（API 36 引入，直接用数值兼容低版本） */
    private static final int TYPE_HINGE_ANGLE = 36;

    private SensorManager sm;
    private Sensor hingeSensor;
    private volatile float lastAngle = -1f;
    private volatile long angleAt = 0L;
    private boolean listening = false;

    private final SensorEventListener listener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event != null && event.values != null && event.values.length > 0) {
                lastAngle = event.values[0];
                angleAt = System.currentTimeMillis();
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    public void start(Activity a) {
        if (listening) return;
        try {
            sm = (SensorManager) a.getSystemService(Activity.SENSOR_SERVICE);
            if (sm != null) {
                hingeSensor = sm.getDefaultSensor(TYPE_HINGE_ANGLE);
                if (hingeSensor != null) {
                    listening = sm.registerListener(listener, hingeSensor,
                            SensorManager.SENSOR_DELAY_UI);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public void stop() {
        if (!listening || sm == null) return;
        try {
            sm.unregisterListener(listener);
        } catch (Throwable ignored) {
        }
        listening = false;
    }

    /**
     * 是否折叠屏手机：通过系统 feature 判定（折叠屏标志或铰链角度传感器）。
     * 普通直板机返回 false，半折相关设置项不显示、半折版式不生效（即使残留手动强制开启偏好）。
     */
    public static boolean isFoldableDevice(android.content.Context c) {
        if (c == null) return false;
        try {
            android.content.pm.PackageManager pm = c.getPackageManager();
            return pm.hasSystemFeature("android.hardware.foldable")
                    || pm.hasSystemFeature("android.hardware.sensor.hinge_angle");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 计算当前是否半折笔记本模式；rootH/rootW 为播放器根视图尺寸 */
    public State evaluate(Activity a, int rootW, int rootH) {
        int mode = AppPrefs.foldMode(a);
        int halfY = rootH > 0 ? rootH / 2 : a.getResources().getDisplayMetrics().heightPixels / 2;
        if (!isFoldableDevice(a)) return new State(false, halfY, "non-foldable");
        if (mode == 1) return new State(true, halfY, "manual");
        if (mode == 2) return new State(false, halfY, "manual-off");

        // 自动模式仅大屏展开态（smallestScreenWidthDp>=600，与横竖持机无关）启用，普通直板手机不误触发；
        // 手动「强制开启」在上面已直接返回 true，横屏同样可进入。
        if (!Ui.isLarge(a) || rootW <= 0 || rootH <= 0) {
            return new State(false, halfY, "shape");
        }

        // 1. Jetpack Window FoldingFeature
        try {
            WindowInfoTracker tracker = WindowInfoTracker.getOrCreate(a);
            WindowLayoutInfo info = tracker.getCurrentWindowLayoutInfo(a);
            if (info != null) {
                List<DisplayFeature> features = info.getDisplayFeatures();
                for (DisplayFeature f : features) {
                    if (!(f instanceof FoldingFeature)) continue;
                    FoldingFeature ff = (FoldingFeature) f;
                    if (ff.getState() == FoldingFeature.State.HALF_OPENED) {
                        android.graphics.Rect b = ff.getBounds();
                        boolean horiz = ff.getOrientation() == FoldingFeature.Orientation.HORIZONTAL
                                || b.width() >= b.height();
                        if (horiz) {
                            int y = b.top;
                            if (y < rootH * 0.25 || y > rootH * 0.75) {
                                y = (b.top + b.bottom) / 2;
                            }
                            if (y < rootH * 0.25 || y > rootH * 0.75) y = halfY;
                            return new State(true, y, "window");
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. 铰链角传感器兜底：45°~150° 之间视为半折（排除展开 180° 与闭合 0°）
        if (lastAngle >= 45f && lastAngle <= 150f
                && System.currentTimeMillis() - angleAt < 10_000L) {
            return new State(true, halfY, "sensor:" + Math.round(lastAngle));
        }
        return new State(false, halfY, "flat");
    }
}
