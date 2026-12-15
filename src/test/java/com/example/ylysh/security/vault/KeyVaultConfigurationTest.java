package com.example.ylysh.security.vault;

import com.example.ylysh.security.kms.SecretProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 密钥中台 KEK 来源接线测试：KMS 优先，未配置或不可用时回退环境变量。
 */
class KeyVaultConfigurationTest {

    private final KeyVaultConfiguration configuration = new KeyVaultConfiguration();

    @Test
    @DisplayName("配置了 kekSecretName 且 KMS 可用：KEK 从 KMS 读取，名称原样传递")
    void resolvesKekFromKms() {
        KeyVaultProperties properties = new KeyVaultProperties();
        properties.setKek("local-kek");
        properties.setKekSecretName("yinling/prod/key-vault-kek");
        SecretProvider provider = name -> {
            assertEquals("yinling/prod/key-vault-kek", name);
            return "kms-kek";
        };

        assertEquals("kms-kek", configuration.resolveKek(properties, provider));
    }

    @Test
    @DisplayName("未配置 kekSecretName 或 KMS 不可用：回退本地 KEK")
    void fallsBackToLocalKek() {
        KeyVaultProperties properties = new KeyVaultProperties();
        properties.setKek("local-kek");

        assertEquals("local-kek", configuration.resolveKek(properties, name -> "kms-kek"));
        assertEquals("local-kek", configuration.resolveKek(properties, null));

        properties.setKekSecretName("  ");
        assertEquals("local-kek", configuration.resolveKek(properties, name -> "kms-kek"));
    }
}
