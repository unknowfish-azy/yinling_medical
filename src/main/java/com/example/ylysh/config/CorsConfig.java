package com.example.ylysh.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

/**
 * 全局跨域配置。
 * <p>
 * 允许来源通过 app.cors.allowed-origins 配置（逗号分隔），默认放行本地开发地址；
 * 部署到局域网或域名时用环境变量 APP_CORS_ALLOWED_ORIGINS 覆盖，无需改代码。
 * 这里不使用通配符 "*"：下面开启了 allowCredentials，任意来源 + 携带凭证既不安全也会被 Spring 拒绝。
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    private final CorsProperties properties;

    public CorsConfig(CorsProperties properties) {
        this.properties = properties;
    }

    /** 测试用：直接给定来源列表 */
    CorsConfig(String allowedOrigins) {
        this(propertiesOf(allowedOrigins));
    }

    private static CorsProperties propertiesOf(String allowedOrigins) {
        CorsProperties properties = new CorsProperties();
        properties.setAllowedOrigins(allowedOrigins);
        return properties;
    }

    private String[] allowedOrigins() {
        return Arrays.stream(properties.getAllowedOrigins().split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOrigins(allowedOrigins())
                .allowedMethods("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "HEAD")
                .allowedHeaders("*")
                .exposedHeaders("*")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
