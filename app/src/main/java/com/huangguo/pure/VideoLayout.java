package com.huangguo.pure;

/** 播放器画面矩形纯函数：不碰 View、不做延迟 post，输入尺寸即可算出精确目标矩形（可单测） */
public final class VideoLayout {

    public static final class Result {
        public final int hostTop;
        public final int hostBottom;
        public final int hostW;
        public final int hostH;
        public final int w;
        public final int h;
        public final float scale;

        Result(int hostTop, int hostBottom, int hostW, int hostH, int w, int h, float scale) {
            this.hostTop = hostTop;
            this.hostBottom = hostBottom;
            this.hostW = hostW;
            this.hostH = hostH;
            this.w = w;
            this.h = h;
            this.scale = scale;
        }
    }

    private VideoLayout() {
    }

    /**
     * 计算竖屏非半折画面尺寸。host 区域 = [hostTop, fullH - hostBottom]。
     * 返回值 w/h 为 TextureView 的 LayoutParams 宽高；fillMode（铺满）时用 scale 做等比放大裁剪，绝不拉伸。
     */
    public static Result portrait(int pw, int fullH, int hostTop, int hostBottom,
                                   boolean fillMode, boolean wide,
                                   float videoAspect, int displayMode, int minHostH) {
        hostTop = Math.max(0, hostTop);
        hostBottom = Math.max(0, hostBottom);
        int hostH = Math.max(minHostH, fullH - hostTop - hostBottom);
        float aspect = displayMode == 2 ? 16f / 9f
                : displayMode == 3 ? 4f / 3f
                : (videoAspect > 0.01f ? videoAspect : 9f / 16f);
        if (fillMode) {
            float a0 = videoAspect > 0.01f ? videoAspect : 9f / 16f;
            int w0 = Math.max(1, pw);
            int h0 = Math.max(1, Math.round(w0 / a0));
            float scale = Math.max(pw / (float) w0, hostH / (float) h0);
            return new Result(hostTop, hostBottom, pw, hostH, w0, h0, scale);
        }
        int w;
        int h;
        if (aspect > 1.02f || wide) {
            w = Math.min(pw, Math.round(hostH * aspect));
            h = Math.max(1, Math.round(w / aspect));
        } else {
            w = pw;
            h = Math.max(Math.round(w / aspect), hostH);
        }
        return new Result(hostTop, hostBottom, pw, hostH, w, h, 1f);
    }

    public static final class LaptopResult {
        public final int videoTop;    // 画面区顶边 Y（px，状态栏下方）
        public final int panelTop;    // 下方面板顶边 Y（px），横屏视频恰好铺满 [videoTop, panelTop]
        public final int w;           // TextureView 宽（px）
        public final int h;           // TextureView 高（px）
        public final float scale;

        LaptopResult(int videoTop, int panelTop, int w, int h) {
            this.videoTop = videoTop;
            this.panelTop = panelTop;
            this.w = w;
            this.h = h;
            this.scale = 1f;
        }
    }

    /**
     * 半折笔记本模式上屏画面计算：
     * - 横屏视频（aspect > 1.02）：宽度铺满整个上屏（w = pw，无左右黑边），高 = pw/aspect，
     *   下方面板顶边紧跟画面底边 panelTop = top + h；若屏幕太矮放不下，则等比缩高并保证下方面板至少有 minPanelH。
     * - 竖屏视频（aspect <= 1.02）：在 [top, splitY] 上半屏内等比 contain 居中，不放大裁剪人脸。
     */
    public static LaptopResult laptop(int pw, int fullH, int top, float videoAspect, int displayMode,
                                      int minPanelH, int splitY) {
        pw = Math.max(1, pw);
        fullH = Math.max(1, fullH);
        top = Math.max(0, Math.min(top, fullH - 1));
        float aspect = displayMode == 2 ? 16f / 9f
                : displayMode == 3 ? 4f / 3f
                : (videoAspect > 0.01f ? videoAspect : 9f / 16f);

        if (aspect > 1.02f) {
            int w = pw;
            int h = Math.max(1, Math.round(w / aspect));
            int maxH = Math.max(1, fullH - Math.max(0, minPanelH) - top);
            if (h > maxH) {
                h = maxH;
                w = Math.min(pw, Math.max(1, Math.round(h * aspect)));
            }
            return new LaptopResult(top, top + h, w, h);
        }

        int split = splitY > 0 ? splitY : fullH / 2;
        split = Math.max(top + 1, Math.min(fullH - Math.max(1, minPanelH), split));
        int hostH = Math.max(1, split - top);
        int h = Math.min(hostH, Math.max(1, Math.round(pw / aspect)));
        int w = Math.min(pw, Math.max(1, Math.round(h * aspect)));
        return new LaptopResult(top, split, w, h);
    }

    /**
     * BOTTOM  gravity 子 View 的中心 Y 对齐到 targetCenterY 所需的 bottomMargin：
     * childBottom = bottomLimit - margin，childCenter = childBottom - rowH/2。
     * 结果夹在 [0, bottomLimit - rowH]，保证行不越出父容器上下边界。
     */
    public static int bottomMarginForCenter(int bottomLimit, int rowH, int targetCenterY) {
        if (bottomLimit <= 0 || rowH <= 0) return 0;
        int m = bottomLimit - targetCenterY - rowH / 2;
        int max = Math.max(0, bottomLimit - rowH);
        return Math.max(0, Math.min(m, max));
    }

    /** 横屏：contain 完整显示；displayMode==1 铺满也用等比放大框，不用 MATCH_PARENT 拉伸 */
    public static Result landscape(int pw, int ph, float videoAspect, int displayMode) {
        float aspect = displayMode == 2 ? 16f / 9f
                : displayMode == 3 ? 4f / 3f
                : videoAspect;
        if (aspect <= 0f) aspect = 16f / 9f;
        if (displayMode == 1) {
            int w = Math.max(pw, Math.round(ph * aspect));
            int h = Math.max(1, Math.round(w / aspect));
            return new Result(0, 0, pw, ph, w, h, 1f);
        }
        int w;
        int h;
        if (aspect > pw / (float) Math.max(1, ph)) {
            w = pw;
            h = Math.max(1, (int) (pw / aspect));
        } else {
            h = ph;
            w = Math.max(1, (int) (ph * aspect));
        }
        return new Result(0, 0, pw, ph, w, h, 1f);
    }
}
