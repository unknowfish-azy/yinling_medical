package com.example.ylysh.security.vault;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 密钥中台配置：加密主密钥、中转内部令牌与一次性种子凭证。
 * <p>
 * 主密钥只允许来自环境变量，禁止写入仓库或配置文件。
 */
@Data
@ConfigurationProperties(prefix = "security.key-vault")
public class KeyVaultProperties {

    /** 总开关；关闭时密钥中台相关 Bean 一律不装配，不影响现有功能 */
    private boolean enabled = false;

    /** 主密钥 KEK，Base64 编码的 32 字节；来源环境变量 KEY_VAULT_KEK */
    private String kek;

    /** 中转服务内部令牌；来源环境变量 KEY_VAULT_RELAY_TOKEN */
    private String relayToken;

    /** 一次性种子凭证密钥，用于把历史明文密钥迁入密文库；来源 KEY_VAULT_SEED_API_KEY */
    private String seedApiKey;

    /** 种子凭证名称 */
    private String seedName = "migrated-settings";

    /** 种子凭证端点 */
    private String seedEndpoint = "";

    /** 种子凭证模型 */
    private String seedModel = "";
}
