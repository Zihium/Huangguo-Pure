package com.huangguo.pure;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class VideoLayoutTest {

    @Test
    public void portraitContainKeepsAspect() {
        VideoLayout.Result r = VideoLayout.portrait(2268, 2440, 140, 1220, false,
                true, 9f / 16f, 0, 300);
        assertEquals(140, r.hostTop);
        assertEquals(1220, r.hostBottom);
        assertEquals(1f, r.scale, 0.001f);
        assertEquals(9f / 16f, r.w / (float) r.h, 0.02f);
    }

    @Test
    public void portraitFillModeScalesWithoutStretching() {
        VideoLayout.Result r = VideoLayout.portrait(1080, 2400, 0, 0, true,
                false, 9f / 16f, 1, 300);
        float ratio = (r.w * r.scale) / (r.h * r.scale);
        assertEquals(9f / 16f, ratio, 0.01f);
        assertTrue(r.scale >= 1f);
        assertTrue(r.h * r.scale >= 2395f || r.w * r.scale >= 1075f);
    }

    @Test
    public void portrait16By9OverridesAspect() {
        VideoLayout.Result r = VideoLayout.portrait(1080, 2200, 120, 200, false,
                false, 9f / 16f, 2, 200);
        assertEquals(16f / 9f, r.w / (float) r.h, 0.02f);
    }

    @Test
    public void landscapeNeverStretchesInFillMode() {
        VideoLayout.Result r = VideoLayout.landscape(2400, 1080, 9f / 16f, 1);
        assertEquals(9f / 16f, r.w / (float) r.h, 0.01f);
        assertTrue(r.w >= 2400 && r.h >= 1080);
        assertEquals(1f, r.scale, 0.001f);
    }

    @Test
    public void landscapeContainFitsInsideScreen() {
        VideoLayout.Result r = VideoLayout.landscape(2400, 1080, 9f / 16f, 0);
        assertTrue(r.w <= 2400);
        assertTrue(r.h <= 1080);
        assertEquals(9f / 16f, r.w / (float) r.h, 0.01f);
    }

    @Test
    public void foldLaptopLandscapeVideoFillsFullWidthOfTopHalf() {
        // 展开内屏横屏 2440x2268，横屏 16:9 视频应铺满上半屏全宽，无左右黑边，面板紧贴画面底边
        VideoLayout.LaptopResult r = VideoLayout.laptop(2440, 2268, 245, 16f / 9f, 0,
                500, 1134);
        assertEquals(2440, r.w);
        assertEquals(245, r.videoTop);
        assertEquals(245 + r.h, r.panelTop);
        assertEquals(16f / 9f, r.w / (float) r.h, 0.01f);
        assertTrue("panel must have room: " + (2268 - r.panelTop), 2268 - r.panelTop >= 500);
        assertEquals(1f, r.scale, 0.001f);
    }

    @Test
    public void foldLaptopLandscapeVideoOnPortraitUnfoldedScreenFillsWidth() {
        // 竖持展开内屏 2268x2440 看横屏 16:9 视频：同样铺满整宽，panelTop 随之下移
        VideoLayout.LaptopResult r = VideoLayout.laptop(2268, 2440, 210, 16f / 9f, 0,
                650, 1220);
        assertEquals(2268, r.w);
        assertEquals(210 + r.h, r.panelTop);
        assertTrue(2440 - r.panelTop >= 650);
    }

    @Test
    public void foldLaptopTinyLandscapeHeightNeverSqueezesOutPanel() {
        // 超矮横屏（手机 1080px 高）：宽度装不下完整 16:9 时等比收缩，并保住下方面板 minPanelH
        VideoLayout.LaptopResult r = VideoLayout.laptop(2400, 1080, 120, 16f / 9f, 0,
                380, 540);
        assertTrue(1080 - r.panelTop >= 380);
        assertEquals(16f / 9f, r.w / (float) r.h, 0.02f);
        assertTrue(r.w <= 2400 && r.h <= 1080 - 120 - 380);
    }

    @Test
    public void foldLaptopPortraitVideoStaysContainedInUpperHalf() {
        VideoLayout.LaptopResult r = VideoLayout.laptop(2268, 2440, 200, 9f / 16f, 0,
                600, 1220);
        assertEquals(1220, r.panelTop);
        int hostH = 1220 - 200;
        assertTrue(r.h <= hostH);
        assertTrue(r.w < 2268);
        assertEquals(9f / 16f, r.w / (float) r.h, 0.02f);
    }

    @Test
    public void bottomMarginAlignsRowCenterToTargetCenter() {
        int bottomLimit = 2000;
        int rowH = 80;
        int target = 1500;
        int m = VideoLayout.bottomMarginForCenter(bottomLimit, rowH, target);
        int actualCenter = bottomLimit - m - rowH / 2;
        assertEquals(target, actualCenter);
    }

    @Test
    public void bottomMarginClampsToBounds() {
        assertEquals(0, VideoLayout.bottomMarginForCenter(2000, 80, 1990));
        int max = 2000 - 80;
        assertEquals(max, VideoLayout.bottomMarginForCenter(2000, 80, 10));
        assertEquals(0, VideoLayout.bottomMarginForCenter(0, 80, 100));
        assertEquals(0, VideoLayout.bottomMarginForCenter(2000, 0, 100));
    }
}
