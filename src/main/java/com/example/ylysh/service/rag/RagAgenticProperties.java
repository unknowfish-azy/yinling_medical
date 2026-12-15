package com.example.ylysh.service.rag;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 自主检索（Agentic RAG）配置：是否允许模型参与规划与边界复核。
 * <p>
 * 由 Spring Boot 的 {@code ConfigurationPropertiesRebinder} 在
 * {@code EnvironmentChangeEvent} 时自动 rebind，是构造器注入 {@code @Value} 的
 * 规范化替代路径：使用方在运行时读取，配置中心推送后无需重启即可生效。
 */
@Data
@ConfigurationProperties(prefix = "care.rag.agentic")
public class RagAgenticProperties {

    /** 是否允许模型做检索规划 */
    private boolean llmPlan = true;
    /** 是否允许模型对边界结论做复核 */
    private boolean llmValidate = true;
}
