package com.example.ylysh.agent;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 数字人形象配置：名称、形象、音色、欢迎语与唤醒词。
 * <p>
 * 唤醒词保留字符串形态，解析与过滤规则仍由 {@link AgentPersona} 负责，
 * 避免绑定层直接切分导致分隔符与去重语义漂移。
 * <p>
 * 由 Spring Boot 的 {@code ConfigurationPropertiesRebinder} 在
 * {@code EnvironmentChangeEvent} 时自动 rebind，是构造器注入 {@code @Value} 的
 * 规范化替代路径：使用方在运行时读取，配置中心推送后无需重启即可生效。
 */
@Data
@ConfigurationProperties(prefix = "care.agent.persona")
public class AgentPersonaProperties {

    /** 形象名称 */
    private String name = AgentPersona.DEFAULT_NAME;
    /** 形象描述 */
    private String avatar = AgentPersona.DEFAULT_AVATAR;
    /** 音色描述 */
    private String voice = AgentPersona.DEFAULT_VOICE;
    /** 欢迎语模板，支持 {name} 与 {elder} 占位 */
    private String greeting = "";
    /** 唤醒词，逗号等分隔，解析规则见 {@link AgentPersona} */
    private String wakeWords = "小犀,灵犀,守护,小灵";
}
