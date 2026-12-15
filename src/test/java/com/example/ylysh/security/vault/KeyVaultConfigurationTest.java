package com.example.ylysh.security.vault;

import com.example.ylysh.security.kms.SecretProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * KEK 来源解析测试：KMS 优先、未配置或不可用时回退本地环境变量，覆盖全部条件分支。
 */
class KeyVaultConfigurationTest {

    /** 环境变量来源的假 KEK */
    private static final String LOCAL_KEK = Base64.getEncoder().encodeToString(new byte[32]);
    /** KMS 来源的假 KEK，用于区分两条来源 */
    private static final String KMS_KEK = Base64.getEncoder().encodeToString(new byte[32]);

    private KeyVaultProperties properties;
    private SecretProvider provider;
    private KeyVaultConfiguration configuration;

    @BeforeEach
    void setUp() {
        properties = new KeyVaultProperties();
        properties.setKek(LOCAL_KEK);
        provider = mock(SecretProvider.class);
        configuration = new KeyVaultConfiguration();
    }

    @Test
    @DisplayName("KMS 命中：已配置密钥名称且 provider 可用时优先返回 KMS 值")
    void resolvesFromKms() {
        properties.setKekSecretName("yinling/prod/kek");
        when(provider.getSecret("yinling/prod/kek")).thenReturn(KMS_KEK);

        assertThat(configuration.resolveKek(properties, provider)).isEqualTo(KMS_KEK);
    }

    @Test
    @DisplayName("回退环境变量：provider 不可用（null）")
    void fallsBackWhenProviderMissing() {
        properties.setKekSecretName("yinling/prod/kek");

        assertThat(configuration.resolveKek(properties, null)).isEqualTo(LOCAL_KEK);
        verifyNoInteractions(provider);
    }

    @Test
    @DisplayName("回退环境变量：未配置密钥名称（null / 空白）")
    void fallsBackWhenSecretNameMissing() {
        assertThat(configuration.resolveKek(properties, provider)).isEqualTo(LOCAL_KEK);

        properties.setKekSecretName("   ");
        assertThat(configuration.resolveKek(properties, provider)).isEqualTo(LOCAL_KEK);

        verifyNoInteractions(provider);
    }

    @Test
    @DisplayName("边界：未配置 kek 且无法回退时返回 null，由 KeyVaultCrypto 快速失败")
    void returnsNullWhenNoKek() {
        properties.setKek(null);

        assertThat(configuration.resolveKek(properties, provider)).isNull();
    }
}
