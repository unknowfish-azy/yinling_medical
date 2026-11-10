package com.example.ylysh.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 全局跨域配置：允许前端开发服务器（默认 http://localhost:5173）直接访问后端 8080 端口接口。
 * <p>
 * 注意：这里显式列出允许的来源，而不是用通配符 "*"。因为下面开启了 allowCredentials，
 * 而 Spring 不允许「任意来源 + 携带凭证」的组合（会报错，也不安全）。
 * 新增部署域名时，在 ALLOWED_ORIGINS 中追加即可。
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    /** 允许跨域访问的前端来源（开发环境默认 5173 端口）。 */
    private static final String[] ALLOWED_ORIGINS = {
            "http://localhost:5173",
            "http://127.0.0.1:5173"
    };

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOrigins(ALLOWED_ORIGINS)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "HEAD")
                .allowedHeaders("*")
                .exposedHeaders("*")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
