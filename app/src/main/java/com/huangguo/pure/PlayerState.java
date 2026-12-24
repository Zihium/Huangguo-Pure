package com.huangguo.pure;

/** 跨 buildUi() / 进程重建需要保留的播放器状态（纯 POJO，可单测） */
public final class PlayerState {

    public int ep = 1;
    public long posMs = 0L;
    public float speed = 1f;
    public float boostSpeed = 2f;
    public int displayMode = 0;
    public boolean locked = false;
    public boolean boostLocked = false;
    public long sleepAt = 0L;

    public void sanitize() {
        if (ep < 1) ep = 1;
        if (posMs < 0) posMs = 0L;
        if (speed < 0.5f || speed > 4f) speed = 1f;
        if (boostSpeed < 1f || boostSpeed > 4f) boostSpeed = 2f;
        if (displayMode < 0 || displayMode > 3) displayMode = 0;
    }
}
