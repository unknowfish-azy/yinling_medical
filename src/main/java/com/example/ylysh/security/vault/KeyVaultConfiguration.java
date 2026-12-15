package com.example.ylysh.security.vault;

import com.example.ylysh.security.kms.SecretProvider;
import org.springframework.beans.factory.ObjectProvider;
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

    /**
     * KEK 解析顺序：配置了 kekSecretName 且 KMS 可用时从 KMS 读取，否则回退环境变量 KEY_VAULT_KEK。
     * 两者都拿不到时 {@link KeyVaultCrypto} 构造会快速失败，不静默降级。
     */
    @Bean
    @ConditionalOnProperty(prefix = "security.key-vault", name = "enabled", havingValue = "true")
    public KeyVaultCrypto keyVaultCrypto(KeyVaultProperties properties,
            ObjectProvider<SecretProvider> secretProvider) {
        return new KeyVaultCrypto(resolveKek(properties, secretProvider.getIfAvailable()),
                properties.getPreviousKek());
    }

    /** 包私有便于测试：KMS 优先，未配置或不可用时回退本地 KEK。 */
    String resolveKek(KeyVaultProperties properties, SecretProvider provider) {
        String kekSecretName = properties.getKekSecretName();
        if (provider != null && kekSecretName != null && !kekSecretName.isBlank()) {
            return provider.getSecret(kekSecretName);
        }
        return properties.getKek();
    }
}
