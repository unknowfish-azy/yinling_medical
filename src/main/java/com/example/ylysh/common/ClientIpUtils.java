package com.example.ylysh.common;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 客户端来源 IP 解析：统一从可信反向代理头取址，避免各接口各取一处导致绕过限流。
 * <p>
 * 约定：Nginx 使用 {@code $proxy_add_x_forwarded_for} 追加真实地址，因此
 * {@code X-Forwarded-For} 首段即客户端真实 IP；{@code X-Real-IP} 为优先项。
 * 若未配置代理头，则回退到容器解析后的远端地址。
 */
public final class ClientIpUtils {

    private static final String UNKNOWN = "unknown";

    private ClientIpUtils() {
    }

    public static String resolve(HttpServletRequest request) {
        if (request == null) {
            return UNKNOWN;
        }
        String realIp = trimToNull(request.getHeader("X-Real-IP"));
        if (realIp != null && !UNKNOWN.equalsIgnoreCase(realIp)) {
            return realIp;
        }
        String forwarded = trimToNull(request.getHeader("X-Forwarded-For"));
        if (forwarded != null) {
            int comma = forwarded.indexOf(',');
            String first = (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
            if (!first.isEmpty() && !UNKNOWN.equalsIgnoreCase(first)) {
                return first;
            }
        }
        String remote = trimToNull(request.getRemoteAddr());
        return remote == null ? UNKNOWN : remote;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
