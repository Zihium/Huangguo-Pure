package com.huangguo.pure;

import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 解码模式选择器：
 *  0 硬解优先（推荐）：硬解码器排前面，软解兜底；
 *  1 仅硬件解码：只用硬件解码器（若过滤后为空则退回完整列表，避免无解码器可用）；
 *  2 软件解码（兼容模式）：软解码器排前面，用于硬解花屏、绿屏、有声音没画面时排查。
 */
public final class DecodeSelector implements MediaCodecSelector {

    private final int mode;

    public DecodeSelector(int mode) {
        this.mode = Math.max(0, Math.min(2, mode));
    }

    @Override
    public List<MediaCodecInfo> getDecoderInfos(String mimeType, boolean requiresSecure,
                                               boolean requiresDecoder)
            throws MediaCodecUtil.DecoderQueryException {
        List<MediaCodecInfo> all = MediaCodecSelector.DEFAULT
                .getDecoderInfos(mimeType, requiresSecure, requiresDecoder);
        if (all == null || all.isEmpty()) return all;
        boolean[] hw = new boolean[all.size()];
        for (int i = 0; i < hw.length; i++) {
            MediaCodecInfo info = all.get(i);
            hw[i] = info.hardwareAccelerated && !info.softwareOnly;
        }
        int[] order = priorityOrder(hw, mode);
        List<MediaCodecInfo> sorted = new ArrayList<>(order.length);
        for (int idx : order) sorted.add(all.get(idx));
        return sorted;
    }

    /** 纯逻辑排序：返回原索引的新顺序（mode 0/1/2 语义同上），供 JVM 单测直接覆盖 */
    public static int[] priorityOrder(boolean[] hardware, int mode) {
        List<Integer> out = new ArrayList<>();
        if (mode == 1) {
            for (int i = 0; i < hardware.length; i++) if (hardware[i]) out.add(i);
            if (out.isEmpty()) {
                for (int i = 0; i < hardware.length; i++) out.add(i);
            }
        } else {
            boolean wantHw = mode == 0;
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < hardware.length; i++) {
                    boolean first = wantHw ? hardware[i] : !hardware[i];
                    if ((pass == 0) == first) out.add(i);
                }
            }
        }
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }
}
