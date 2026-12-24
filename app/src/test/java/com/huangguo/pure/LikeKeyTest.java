package com.huangguo.pure;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class LikeKeyTest {

    @Test
    public void videoLikeKeyUsesEpisodeNotVideoId() {
        assertEquals("video:117:3", Store.videoLikeKey(117, 3));
        assertEquals("video:117:1", Store.videoLikeKey(117, 0));
        assertEquals("video:117:1", Store.videoLikeKey(117, -5));
    }

    @Test
    public void videoIdFromLikeKeyParsesCanonicalLegacyAndBadKeys() {
        assertEquals(Long.valueOf(117), Store.videoIdFromLikeKey("video:117:3"));
        assertEquals(Long.valueOf(117), Store.videoIdFromLikeKey("video:117:117"));
        assertEquals(Long.valueOf(117), Store.videoIdFromLikeKey("video:117"));
        assertNull(Store.videoIdFromLikeKey("video:"));
        assertNull(Store.videoIdFromLikeKey("video:abc:1"));
        assertNull(Store.videoIdFromLikeKey("video:0:1"));
        assertNull(Store.videoIdFromLikeKey("video:-9:1"));
        assertNull(Store.videoIdFromLikeKey("vcomment:5:1"));
        assertNull(Store.videoIdFromLikeKey("videolike:117:3"));
        assertNull(Store.videoIdFromLikeKey(null));
    }

    @Test
    public void episodeFromVideoLikeKeyReadsEpisodeOrDefaultsOne() {
        assertEquals(3, Store.episodeFromVideoLikeKey("video:117:3"));
        assertEquals(1, Store.episodeFromVideoLikeKey("video:117"));
        assertEquals(1, Store.episodeFromVideoLikeKey("video:117:"));
        assertEquals(1, Store.episodeFromVideoLikeKey("video:117:abc"));
        assertEquals(1, Store.episodeFromVideoLikeKey(null));
    }
}
