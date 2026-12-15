package com.example.ylysh.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 跨域配置：允许的来源列表（逗号分隔）。
 * <p>
 * 保留字符串形态，切分与过滤规则仍由 {@code CorsConfig} 负责，避免绑定层语义漂移。
 * <p>
 * 由 Spring Boot 的 {@code ConfigurationPropertiesRebinder} 在
 * {@code EnvironmentChangeEvent} 时自动 rebind，是构造器注入 {@code @Value} 的
 * 规范化替代路径：使用方在运行时读取，配置中心推送后无需重启即可生效。
 */
@Data
@ConfigurationProperties(prefix = "app.cors")
public class CorsProperties {

    /** 允许的来源，逗号分隔；默认放行本地开发地址 */
    private String allowedOrigins = "http://localhost:5173,http://127.0.0.1:5173";
}
