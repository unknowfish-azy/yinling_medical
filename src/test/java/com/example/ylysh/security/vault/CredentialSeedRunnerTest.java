package com.example.ylysh.security.vault;

import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.service.ApiCredentialService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 种子凭证初始化测试：仅在配置了密钥且凭证表为空时迁入一次，且初始禁用。
 */
class CredentialSeedRunnerTest {

    /** 测试专用假密钥，禁止在测试中使用真实凭证 */
    private static final String SEED = "sk-unittest-seed-00000000";

    private ApiCredentialService credentialService;
    private KeyVaultProperties properties;
    private CredentialSeedRunner runner;

    @BeforeEach
    void setUp() {
        credentialService = mock(ApiCredentialService.class);
        properties = new KeyVaultProperties();
        runner = new CredentialSeedRunner(credentialService, properties);
    }

    @Test
    @DisplayName("未配置种子密钥：不做任何操作")
    void blankSeedDoesNothing() {
        properties.setSeedApiKey("  ");

        runner.run(null);

        verify(credentialService, never()).list(any());
    }

    @Test
    @DisplayName("凭证表非空：不覆盖已有数据")
    void nonEmptyTableSkipsSeed() {
        properties.setSeedApiKey(SEED);
        when(credentialService.list(null)).thenReturn(List.of(new ApiCredential()));

        runner.run(null);

        verify(credentialService, never()).create(any(), any());
    }

    @Test
    @DisplayName("空表：按配置迁入一条凭证，操作人为 system")
    void emptyTableSeedsOnce() {
        properties.setSeedApiKey(SEED);
        properties.setSeedName("migrated-settings");
        properties.setSeedEndpoint("https://api.deepseek.com/anthropic");
        properties.setSeedModel("deepseek-chat");
        when(credentialService.list(null)).thenReturn(List.of());

        runner.run(null);

        ArgumentCaptor<ApiCredentialRequest> captor = ArgumentCaptor.forClass(ApiCredentialRequest.class);
        verify(credentialService).create(captor.capture(), eq("system"));
        ApiCredentialRequest request = captor.getValue();
        assertThat(request.getName()).isEqualTo("migrated-settings");
        assertThat(request.getProvider())
                .isEqualTo(ApiCredential.PROVIDER_CUSTOM);
        assertThat(request.getChannel()).isEqualTo("llm");
        assertThat(request.getEndpoint())
                .isEqualTo("https://api.deepseek.com/anthropic");
        assertThat(request.getSecret()).isEqualTo(SEED);
    }

    @Test
    @DisplayName("边界：种子密钥为 null 时不查询凭证表")
    void nullSeedSkipsWithoutListing() {
        properties.setSeedApiKey(null);

        runner.run(null);

        verify(credentialService, never()).list(any());
    }

    @Test
    @DisplayName("空表：迁入请求携带固定备注，密钥原样传入")
    void seedRequestCarriesFixedRemark() {
        properties.setSeedApiKey(SEED);
        when(credentialService.list(null)).thenReturn(List.of());

        runner.run(null);

        ArgumentCaptor<ApiCredentialRequest> captor = ArgumentCaptor.forClass(ApiCredentialRequest.class);
        verify(credentialService).create(captor.capture(), eq("system"));
        assertThat(captor.getValue().getRemark()).contains("迁入");
        assertThat(captor.getValue().getSecret()).isEqualTo(SEED);
    }
}
