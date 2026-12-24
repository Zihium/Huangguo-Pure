package com.huangguo.pure;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PlayerStateTest {

    @Test
    public void sanitizeClampsOutOfRangeValues() {
        PlayerState st = new PlayerState();
        st.ep = 0;
        st.posMs = -50L;
        st.speed = 99f;
        st.boostSpeed = 0.2f;
        st.displayMode = 7;
        st.sanitize();
        assertEquals(1, st.ep);
        assertEquals(0L, st.posMs);
        assertEquals(1f, st.speed, 0.001f);
        assertEquals(2f, st.boostSpeed, 0.001f);
        assertEquals(0, st.displayMode);
    }

    @Test
    public void sanitizeKeepsValidState() {
        PlayerState st = new PlayerState();
        st.ep = 12;
        st.posMs = 45000L;
        st.speed = 1.5f;
        st.boostSpeed = 3f;
        st.displayMode = 2;
        st.locked = true;
        st.sanitize();
        assertEquals(12, st.ep);
        assertEquals(45000L, st.posMs);
        assertEquals(1.5f, st.speed, 0.001f);
        assertEquals(3f, st.boostSpeed, 0.001f);
        assertEquals(2, st.displayMode);
        assertEquals(true, st.locked);
    }
}
