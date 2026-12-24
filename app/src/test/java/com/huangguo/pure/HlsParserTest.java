package com.huangguo.pure;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class HlsParserTest {

    @Test
    public void masterPicksHighestBandwidthVariant() {
        String master = "#EXTM3U\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=640x360\n"
                + "low/index.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1920x1080\n"
                + "hd/index.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720\n"
                + "mid/index.m3u8\n";
        String best = HlsParser.masterBestVariantUrl(master,
                "https://cdn.example.com/a/b/master.m3u8?token=1");
        assertEquals("https://cdn.example.com/a/b/hd/index.m3u8", best);
    }

    @Test
    public void mediaPlaylistTracksSequenceKeyRotationAndNone() throws Exception {
        String m3u8 = "#EXTM3U\n"
                + "#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-MEDIA-SEQUENCE:100\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"../key.key\"\n"
                + "#EXTINF:6.0,\n"
                + "seg0.ts\n"
                + "#EXTINF:6.0,\n"
                + "seg1.ts\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"k2.key\",IV=0x0000000000000000000000000000002A\n"
                + "#EXTINF:6.0,\n"
                + "seg2.ts\n"
                + "#EXT-X-KEY:METHOD=NONE\n"
                + "#EXTINF:6.0,\n"
                + "seg3.ts\n";
        HlsParser.Playlist p = HlsParser.parsePlaylist(m3u8,
                "https://cdn.example.com/vid/index.m3u8");
        assertEquals(100L, p.mediaSeq);
        assertEquals(4, p.segs.size());
        assertEquals("https://cdn.example.com/vid/seg0.ts", p.segs.get(0).url);
        assertEquals("https://cdn.example.com/key.key", p.segs.get(0).keyUri);
        assertEquals(100L, p.segs.get(0).seq);
        assertEquals(101L, p.segs.get(1).seq);
        assertEquals("https://cdn.example.com/vid/k2.key", p.segs.get(2).keyUri);

        byte[] derived101 = HlsParser.ivForSegment(p.segs.get(1).ivHex, p.segs.get(1).seq);
        assertEquals(0, derived101[14] & 0xFF);
        assertEquals(101, derived101[15] & 0xFF);
        // 前 14 字节都为 0（101 = 0x65）
        for (int i = 0; i < 14; i++) assertEquals(0, derived101[i]);

        byte[] explicit = HlsParser.ivForSegment(p.segs.get(2).ivHex, p.segs.get(2).seq);
        assertEquals(0x2A, explicit[15] & 0xFF);

        assertNull(p.segs.get(3).keyUri);
        assertNull(p.segs.get(3).ivHex);
    }

    @Test
    public void ivFromSeqMatchesAes128Spec() {
        byte[] iv = HlsParser.ivFrom(null, 0x0102L);
        byte[] expected = new byte[16];
        expected[14] = 1;
        expected[15] = 2;
        assertArrayEquals(expected, iv);
    }
}
