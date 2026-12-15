package com.example.ylysh.config;

import com.example.ylysh.agent.AgentPersonaProperties;
import com.example.ylysh.agent.AgentReasoningProperties;
import com.example.ylysh.service.knowledge.KnowledgeProperties;
import com.example.ylysh.service.multimodal.MultimodalProperties;
import com.example.ylysh.service.ocr.OcrProperties;
import com.example.ylysh.service.rag.RagAgenticProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 统一启用阶段 2 批次 B2 迁移涉及的配置属性绑定。
 * <p>
 * 这些 {@code @ConfigurationProperties} Bean 在 {@code EnvironmentChangeEvent} 时
 * 由 Spring Boot 的 {@code ConfigurationPropertiesRebinder} 自动 rebind，
 * 无需 {@code @RefreshScope}。
 */
@Configuration
@EnableConfigurationProperties({
        MultimodalProperties.class,
        OcrProperties.class,
        AgentPersonaProperties.class,
        AgentReasoningProperties.class,
        RagAgenticProperties.class,
        KnowledgeProperties.class,
        CorsProperties.class,
        HuaweiCloudProperties.class
})
public class ConfigCenterPropertiesConfiguration {
}
