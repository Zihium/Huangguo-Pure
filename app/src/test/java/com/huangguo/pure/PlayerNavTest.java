package com.huangguo.pure;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PlayerNavTest {

    @Test
    public void backExitsImmediatelyWhenNoOverlayOpen() {
        // 与横竖屏无关：系统横屏锁定下也不存在 landscape 分支
        assertEquals(PlayerNav.EXIT, PlayerNav.backAction(
                false, false, false, false, false, false, false, false));
    }

    @Test
    public void backClosesTopmostOverlayBeforeExit() {
        assertEquals(PlayerNav.UNLOCK, PlayerNav.backAction(
                true, true, true, false, false, false, false, false));
        assertEquals(PlayerNav.HIDE_MORE, PlayerNav.backAction(
                false, true, true, false, false, false, false, false));
        assertEquals(PlayerNav.CLOSE_PANEL, PlayerNav.backAction(
                false, false, true, true, false, false, false, false));
        assertEquals(PlayerNav.HIDE_DOWNLOAD, PlayerNav.backAction(
                false, false, false, true, true, false, false, false));
        assertEquals(PlayerNav.HIDE_CHOICE, PlayerNav.backAction(
                false, false, false, false, true, true, false, false));
        assertEquals(PlayerNav.HIDE_CAST_REMOTE, PlayerNav.backAction(
                false, false, false, false, false, true, true, false));
        assertEquals(PlayerNav.EXIT_CLEAN, PlayerNav.backAction(
                false, false, false, false, false, false, true, true));
        assertEquals(PlayerNav.HIDE_SPEED_POP, PlayerNav.backAction(
                false, false, false, false, false, false, false, true));
    }

    @Test
    public void topBarArrowAlwaysExitsDirectly() {
        assertEquals(PlayerNav.EXIT, PlayerNav.arrowAction());
    }
}
