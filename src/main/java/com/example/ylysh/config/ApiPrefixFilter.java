package com.example.ylysh.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 剥离前端的 {@code /backend} 接口前缀。
 * <p>
 * 前端统一用 {@code /backend/**} 区分「接口请求」与「页面路由」（见 ylysh-web/src/config.js）：
 * 开发环境由 Vite proxy 剥掉，容器部署由 Nginx 的 {@code location /backend/} 剥掉。
 * 但把前端打进 jar 由 Spring Boot 直接托管时没有这一层代理，请求会落到静态资源处理器，
 * 报 {@code No static resource backend/api/...}，登录等接口全部 404。
 * <p>
 * 这里在 Servlet 层统一剥掉前缀，使同一份打包产物在三种部署方式下行为一致：
 * {@code /backend/api/auth/login} 与 {@code /api/auth/login} 等价。
 * 不在前缀下的请求原样透传，不影响既有接口与 MCP 等对外协议路径。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class ApiPrefixFilter extends OncePerRequestFilter {

    /** 前端使用的接口前缀。 */
    public static final String PREFIX = "/backend";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (!PREFIX.equals(path) && !path.startsWith(PREFIX + "/")) {
            chain.doFilter(request, response);
            return;
        }
        String stripped = path.substring(PREFIX.length());
        chain.doFilter(new PrefixedRequest(request, stripped.isEmpty() ? "/" : stripped), response);
    }

    /** 把请求路径换成去掉前缀后的值，供后续拦截器映射与控制器匹配使用。 */
    private static final class PrefixedRequest extends HttpServletRequestWrapper {

        private final String path;

        private PrefixedRequest(HttpServletRequest request, String path) {
            super(request);
            this.path = path;
        }

        @Override
        public String getRequestURI() {
            return getContextPath() + path;
        }

        @Override
        public String getServletPath() {
            return path;
        }

        @Override
        public StringBuffer getRequestURL() {
            StringBuffer url = new StringBuffer();
            String scheme = getScheme();
            int port = getServerPort();
            url.append(scheme).append("://").append(getServerName());
            if (("http".equals(scheme) && port != 80) || ("https".equals(scheme) && port != 443)) {
                url.append(':').append(port);
            }
            return url.append(getRequestURI());
        }
    }
}
