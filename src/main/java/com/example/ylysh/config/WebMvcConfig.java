package com.example.ylysh.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 家属端与老人端接口统一鉴权（按 token 中的 role 隔离），登录注册接口放行。
 */
@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                // SSE 使用 EventSource，无法自定义请求头，改由接口内部手动校验 query 中的 token
                .excludePathPatterns("/api/auth/**", "/api/events/**", "/api/community/auth/**");
    }
}
