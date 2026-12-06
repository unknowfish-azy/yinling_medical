package com.example.ylysh.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文本编码兜底测试：覆盖正常中文、问号脏值、替换符与控制字符。
 */
class TextEncodingUtilsTest {

    @Test
    void keepsValidChineseAndTrimsSpace() {
        assertEquals("儿子", TextEncodingUtils.sanitize("  儿子  ", "家属"));
        assertFalse(TextEncodingUtils.isCorrupted("女儿"));
    }

    @Test
    void replacesQuestionMarkNoise() {
        assertEquals("家属", TextEncodingUtils.sanitize("??", "家属"));
        assertEquals("家属", TextEncodingUtils.sanitize("？？", "家属"));
        assertTrue(TextEncodingUtils.isCorrupted("?"));
    }

    @Test
    void replacesUnicodeReplacementAndControlChars() {
        assertEquals("家属", TextEncodingUtils.sanitize("\uFFFD", "家属"));
        assertEquals("家属", TextEncodingUtils.sanitize("儿\u0007子", "家属"));
    }

    @Test
    void replacesBlankAndNull() {
        assertEquals("家属", TextEncodingUtils.sanitize("", "家属"));
        assertEquals("家属", TextEncodingUtils.sanitize("   ", "家属"));
        assertEquals("家属", TextEncodingUtils.sanitize(null, "家属"));
        assertEquals("", TextEncodingUtils.sanitize(null, null));
    }

    @Test
    void detectsUnpairedSurrogateThatCannotRoundTripUtf8() {
        String broken = "\uD800";
        assertTrue(TextEncodingUtils.isCorrupted(broken));
        assertEquals("家属", TextEncodingUtils.sanitize(broken, "家属"));
    }
}