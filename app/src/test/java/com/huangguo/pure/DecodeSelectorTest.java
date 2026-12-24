package com.huangguo.pure;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;

public class DecodeSelectorTest {

    @Test
    public void hardwareFirstPutsHwBeforeSwKeepingOrder() {
        int[] order = DecodeSelector.priorityOrder(new boolean[]{false, true, false, true}, 0);
        assertArrayEquals(new int[]{1, 3, 0, 2}, order);
    }

    @Test
    public void softwareFirstPutsSwBeforeHw() {
        int[] order = DecodeSelector.priorityOrder(new boolean[]{false, true, false}, 2);
        assertArrayEquals(new int[]{0, 2, 1}, order);
    }

    @Test
    public void hardwareOnlyFiltersSoftwareAndFallsBackWhenNoHw() {
        assertArrayEquals(new int[]{1, 2},
                DecodeSelector.priorityOrder(new boolean[]{false, true, true}, 1));
        assertArrayEquals(new int[]{0, 1},
                DecodeSelector.priorityOrder(new boolean[]{false, false}, 1));
    }
}
