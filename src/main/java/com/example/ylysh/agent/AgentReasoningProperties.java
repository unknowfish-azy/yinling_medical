package com.example.ylysh.agent;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 答复自校验配置。
 * <p>
 * 由 Spring Boot 的 {@code ConfigurationPropertiesRebinder} 在
 * {@code EnvironmentChangeEvent} 时自动 rebind，是构造器注入 {@code @Value} 的
 * 规范化替代路径：使用方在运行时读取，配置中心推送后无需重启即可生效。
 */
@Data
@ConfigurationProperties(prefix = "care.agent.reasoning")
public class AgentReasoningProperties {

    /** 是否启用答复自校验（生成后复核并按需修订） */
    private boolean verifyEnabled = true;
}
