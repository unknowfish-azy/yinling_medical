package com.example.ylysh.service.knowledge;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 知识检索配置。
 * <p>
 * 由 Spring Boot 的 {@code ConfigurationPropertiesRebinder} 在
 * {@code EnvironmentChangeEvent} 时自动 rebind，是构造器注入 {@code @Value} 的
 * 规范化替代路径：使用方在运行时读取，配置中心推送后无需重启即可生效。
 */
@Data
@ConfigurationProperties(prefix = "care.knowledge")
public class KnowledgeProperties {

    /** 语义相似度下限，低于该值的命中不参与评分 */
    private double semanticMin = 0.35;
}
