package com.example.ylysh.service;

import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.entity.ApiCredentialAudit;
import com.example.ylysh.mapper.ApiCredentialAuditMapper;
import com.example.ylysh.mapper.ApiCredentialMapper;
import com.example.ylysh.security.vault.KeyVaultCrypto;
import com.example.ylysh.service.impl.ApiCredentialServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 凭证管理测试：密文落库、生命周期状态机、删除擦除与中转解析。
 */
class ApiCredentialServiceImplTest {

    /** 测试专用假密钥，禁止在测试中使用真实凭证 */
    private static final String SECRET = "sk-unittest-0000000000000000";
    private static final String KEK = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String ROTATED_SECRET = "sk-unittest-rotated-00000000";

    private ApiCredentialMapper mapper;
    private ApiCredentialAuditMapper auditMapper;
    private ApiCredentialServiceImpl service;
    private ApiCredential stored;

    @BeforeEach
    void setUp() {
        mapper = mock(ApiCredentialMapper.class);
        auditMapper = mock(ApiCredentialAuditMapper.class);
        service = new ApiCredentialServiceImpl(mapper, auditMapper, new KeyVaultCrypto(KEK));
        when(mapper.insert(any(ApiCredential.class))).thenAnswer(invocation -> {
            stored = invocation.getArgument(0);
            stored.setId(1L);
            return 1;
        });
        when(mapper.updateById(any(ApiCredential.class))).thenReturn(1);
        when(mapper.selectById(1L)).thenAnswer(invocation -> stored);
    }

    private ApiCredentialRequest request(String secret) {
        ApiCredentialRequest request = new ApiCredentialRequest();
        request.setName("deepseek");
        request.setProvider(ApiCredential.PROVIDER_CUSTOM);
        request.setChannel("llm");
        request.setEndpoint("https://api.deepseek.com/anthropic");
        request.setModel("deepseek-chat");
        request.setSecret(secret);
        return request;
    }

    @Test
    @DisplayName("新增：密钥只存密文与掩码，初始禁用，写创建审计")
    void createStoresCipherOnly() {
        ApiCredential entity = service.create(request(SECRET), "admin:1");

        assertThat(entity.getId()).isEqualTo(1L);
        assertThat(entity.getSecretCipher()).isNotBlank().doesNotContain(SECRET);
        assertThat(entity.getDekCipher()).isNotBlank().doesNotContain(SECRET);
        assertThat(entity.getSecretMask()).isEqualTo("sk-unit****00");
        assertThat(entity.getStatus()).isEqualTo(ApiCredential.STATUS_DISABLED);
        assertThat(entity.getKeyVersion()).isEqualTo(1);
        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "CREATE".equals(audit.getAction())
                        && audit.getDetail().contains("mask=sk-unit****00")
                        && !audit.getDetail().contains(SECRET)));
    }

    @Test
    @DisplayName("新增：名称或密钥为空直接拒绝，不落库")
    void createRejectsBlankFields() {
        assertThatThrownBy(() -> service.create(request("  "), "admin:1"))
                .isInstanceOf(IllegalArgumentException.class);
        ApiCredentialRequest noName = request(SECRET);
        noName.setName(null);
        assertThatThrownBy(() -> service.create(noName, "admin:1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("更新：传入新密钥才轮换并递增版本，密文同步更新")
    void updateRotatesKey() {
        service.create(request(SECRET), "admin:1");
        String oldCipher = stored.getSecretCipher();
        ApiCredentialRequest update = request(ROTATED_SECRET);
        update.setModel("deepseek-chat-v3");

        ApiCredential entity = service.update(1L, update, "admin:1");

        assertThat(entity.getKeyVersion()).isEqualTo(2);
        assertThat(entity.getModel()).isEqualTo("deepseek-chat-v3");
        assertThat(entity.getSecretCipher()).isNotEqualTo(oldCipher);
        service.changeStatus(1L, ApiCredential.STATUS_ACTIVE, "admin:1");
        assertThat(service.resolve(1L).secret()).isEqualTo(ROTATED_SECRET);
    }

    @Test
    @DisplayName("删除：清空两段密文并置 DELETED，审计记录擦除动作")
    void deleteErasesCipher() {
        service.create(request(SECRET), "admin:1");

        service.delete(1L, "admin:1");

        assertThat(stored.getStatus()).isEqualTo(ApiCredential.STATUS_DELETED);
        assertThat(stored.getSecretCipher()).isEmpty();
        assertThat(stored.getDekCipher()).isEmpty();
        assertThat(stored.getSecretMask()).isEmpty();
        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "DELETE".equals(audit.getAction())
                        && audit.getDetail().contains("cipher-erased")));
        assertThatThrownBy(() -> service.resolve(1L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("启用后才能被中转解析，禁用与删除一律拒绝")
    void resolveRequiresActiveStatus() {
        service.create(request(SECRET), "admin:1");
        assertThatThrownBy(() -> service.resolve(1L)).isInstanceOf(IllegalStateException.class);

        service.changeStatus(1L, ApiCredential.STATUS_ACTIVE, "admin:1");
        assertThat(service.resolve(1L).secret()).isEqualTo(SECRET);

        service.changeStatus(1L, ApiCredential.STATUS_DISABLED, "admin:1");
        assertThatThrownBy(() -> service.resolve(1L)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("状态机：仅允许 ACTIVE/DISABLED，非法状态拒绝")
    void changeStatusRejectsUnknown() {
        service.create(request(SECRET), "admin:1");
        assertThatThrownBy(() -> service.changeStatus(1L, "DELETED", "admin:1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("中转调用后记录最近使用时间并写审计")
    void recordRelayWritesAudit() {
        service.create(request(SECRET), "admin:1");

        service.recordRelay(1L);

        verify(mapper).updateById(ArgumentMatchers.argThat(
                (ApiCredential credential) -> credential.getLastUsedAt() != null));
        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "RELAY".equals(audit.getAction())));
    }
}
