package com.example.ylysh.security.vault;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 密钥中台装配：仅在 security.key-vault.enabled=true 时启用，
 * 关闭时不存在任何密钥中台 Bean，现有功能不受影响。
 */
@Configuration
@EnableConfigurationProperties({KeyVaultProperties.class,
        KeyVaultHealthProperties.class, KeyVaultCleanupProperties.class})
public class KeyVaultConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "security.key-vault", name = "enabled", havingValue = "true")
    public KeyVaultCrypto keyVaultCrypto(KeyVaultProperties properties) {
        return new KeyVaultCrypto(properties.getKek());
    }
}
