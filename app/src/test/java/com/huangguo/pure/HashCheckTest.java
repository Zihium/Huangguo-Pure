package com.huangguo.pure;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HashCheckTest {

    @Test
    public void expectedHexParsesSha256Prefix() {
        String hex64 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        assertEquals(hex64, HashCheck.expectedHex("sha256:" + hex64));
        assertEquals(hex64, HashCheck.expectedHex(hex64));
        assertNull(HashCheck.expectedHex(""));
        assertNull(HashCheck.expectedHex(null));
        assertNull(HashCheck.expectedHex("sha256:zzzz"));
    }

    @Test
    public void sha256MatchesKnownVector() throws Exception {
        File f = File.createTempFile("hg-hash-test", ".bin");
        try {
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write("abc".getBytes(StandardCharsets.UTF_8));
            }
            String expect = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
            assertEquals(expect, HashCheck.sha256Hex(f));
            assertTrue(HashCheck.matches(f, "sha256:" + expect));
            assertFalse(HashCheck.matches(f, "sha256:" + "0".repeat(64)));
            // 无 digest 字段的旧 Release 不阻断
            assertTrue(HashCheck.matches(f, ""));
        } finally {
            f.delete();
        }
    }
}
