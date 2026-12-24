package com.huangguo.pure;

/**
 * 播放器返回动作纯决策（可单测）。
 * 核心原则：横屏 / 折叠屏展开态 / 系统锁定横屏时，返回必须能退出播放器，
 * 绝不因为 display rotation 没变成 0 而反复请求 PORTRAIT 死循环。
 */
public final class PlayerNav {

    public static final int EXIT = 0;
    public static final int UNLOCK = 1;
    public static final int HIDE_MORE = 2;
    public static final int CLOSE_PANEL = 3;
    public static final int HIDE_DOWNLOAD = 4;
    public static final int HIDE_CHOICE = 5;
    public static final int HIDE_CAST_REMOTE = 6;
    public static final int EXIT_CLEAN = 7;
    public static final int HIDE_SPEED_POP = 8;

    private PlayerNav() {
    }

    /** 系统返回键：先关浮层/解锁，无浮层时 EXIT（退出播放页） */
    public static int backAction(boolean locked, boolean moreOpen, boolean panelOpen,
                                 boolean downloadOpen, boolean choiceOpen, boolean castRemoteOpen,
                                 boolean cleanMode, boolean speedPopOpen) {
        if (locked) return UNLOCK;
        if (moreOpen) return HIDE_MORE;
        if (panelOpen) return CLOSE_PANEL;
        if (downloadOpen) return HIDE_DOWNLOAD;
        if (choiceOpen) return HIDE_CHOICE;
        if (castRemoteOpen) return HIDE_CAST_REMOTE;
        if (cleanMode) return EXIT_CLEAN;
        if (speedPopOpen) return HIDE_SPEED_POP;
        return EXIT;
    }

    /** 顶栏返回箭头：任何时候都直接退出播放页，不先转竖屏 */
    public static int arrowAction() {
        return EXIT;
    }
}
