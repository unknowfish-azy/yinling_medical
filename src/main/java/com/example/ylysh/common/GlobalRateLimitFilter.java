package com.example.ylysh.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * 全局写接口默认限流：对未单独配置限流的 POST/PUT/DELETE/PATCH 请求按来源 IP 计数。
 * <p>
 * 业务接口仍可在控制器内用 {@link RateLimitService} 做更细粒度配额；本过滤器只提供
 * 兜底防刷，避免脚本批量灌库。密钥/令牌类接口请通过 {@code app.rate-limit} 调整或关闭。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.rate-limit", name = "enabled", havingValue = "true", matchIfMissing = true)
public class GlobalRateLimitFilter extends OncePerRequestFilter {

    private static final Set<String> MUTATING_METHODS = Set.of("POST", "PUT", "DELETE", "PATCH");
    private static final String KEY_PREFIX = "global:write:";

    private final RateLimitService rateLimitService;

    @Value("${app.rate-limit.limit:120}")
    private int limit;

    @Value("${app.rate-limit.window-seconds:60}")
    private long windowSeconds;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String method = request.getMethod().toUpperCase();
        if (!MUTATING_METHODS.contains(method)) {
            return true;
        }
        String uri = request.getRequestURI();
        return !uri.startsWith("/api/") && !uri.startsWith("/acapi/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String key = KEY_PREFIX + clientIp(request);
        if (!rateLimitService.tryAcquire(key, limit, windowSeconds * 1000)) {
            response.setStatus(429);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write("{\"code\":429,\"message\":\"请求过于频繁，请稍后再试\",\"data\":null}");
            return;
        }
        filterChain.doFilter(request, response);
    }

    /** 反向代理场景下取 X-Forwarded-For 首段，否则用容器解析后的远端地址 */
    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        return request.getRemoteAddr();
    }
}
