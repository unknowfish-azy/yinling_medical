package com.example.ylysh.common;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * 文本编码校验：识别写入前已被替换为问号或 Unicode 替换符的脏数据。
 * <p>
 * 联系人关系等短文本一旦在编译、表单或脚本环节丢失编码，就会被写成
 * {@code ??}、{@code ？？} 或 {@code \uFFFD}。读取链路再正确也只能原样展示，
 * 因此在写入和返回两个环节统一做兜底。
 */
public final class TextEncodingUtils {

    private static final Pattern ONLY_QUESTION_MARKS = Pattern.compile("^[?？]+$");
    private static final char UNICODE_REPLACEMENT = '\uFFFD';

    private TextEncodingUtils() {
    }

    /** 是否属于已损坏的文本：空串、纯问号、替换符、控制字符或无法 UTF-8 往返。 */
    public static boolean isCorrupted(String value) {
        if (value == null) {
            return true;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || ONLY_QUESTION_MARKS.matcher(trimmed).matches()) {
            return true;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char current = trimmed.charAt(i);
            if (current == UNICODE_REPLACEMENT || Character.isISOControl(current)) {
                return true;
            }
        }
        return !isUtf8RoundTripStable(trimmed);
    }

    /** 清洗短文本：损坏或为空时返回兜底值，正常文本去掉首尾空白。 */
    public static String sanitize(String value, String fallback) {
        String safeFallback = fallback == null ? "" : fallback.trim();
        if (value == null) {
            return safeFallback;
        }
        String trimmed = value.trim();
        return isCorrupted(trimmed) ? safeFallback : trimmed;
    }

    private static boolean isUtf8RoundTripStable(String value) {
        String roundTrip = new String(value.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        return value.equals(roundTrip);
    }
}