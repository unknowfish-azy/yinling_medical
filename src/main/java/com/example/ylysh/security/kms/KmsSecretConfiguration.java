package com.example.ylysh.security.kms;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * KMS 条件装配：只有 {@code security.kms.enabled=true} 时才创建 Provider。
 * 默认关闭，保证现有环境变量注入方式不受影响。
 */
@Configuration
@EnableConfigurationProperties(KmsSecretProperties.class)
public class KmsSecretConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "security.kms", name = "enabled", havingValue = "true")
    public SecretProvider kmsSecretProvider(KmsSecretProperties properties) {
        return new KmsSecretProvider(properties);
    }
}