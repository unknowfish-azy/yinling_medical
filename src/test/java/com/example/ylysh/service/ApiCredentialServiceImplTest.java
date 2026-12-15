package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.entity.ApiCredentialAudit;
import com.example.ylysh.mapper.ApiCredentialAuditMapper;
import com.example.ylysh.mapper.ApiCredentialMapper;
import com.example.ylysh.security.vault.KeyVaultCrypto;
import com.example.ylysh.service.impl.ApiCredentialServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;

import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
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

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), ApiCredential.class);
    }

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
        assertThat(entity.getSecretMask()).isEqualTo("sk-u****00");
        assertThat(entity.getStatus()).isEqualTo(ApiCredential.STATUS_DISABLED);
        assertThat(entity.getKeyVersion()).isEqualTo(1);
        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "CREATE".equals(audit.getAction())
                        && audit.getDetail().contains("mask=sk-u****00")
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
        assertThat(service.resolve(1L, "test-caller").secret()).isEqualTo(ROTATED_SECRET);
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
        assertThatThrownBy(() -> service.resolve(1L, "test-caller")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("启用后才能被中转解析，禁用与删除一律拒绝")
    void resolveRequiresActiveStatus() {
        service.create(request(SECRET), "admin:1");
        assertThatThrownBy(() -> service.resolve(1L, "test-caller")).isInstanceOf(IllegalStateException.class);

        service.changeStatus(1L, ApiCredential.STATUS_ACTIVE, "admin:1");
        assertThat(service.resolve(1L, "test-caller").secret()).isEqualTo(SECRET);

        service.changeStatus(1L, ApiCredential.STATUS_DISABLED, "admin:1");
        assertThatThrownBy(() -> service.resolve(1L, "test-caller")).isInstanceOf(IllegalStateException.class);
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

        service.recordRelay(1L, "agent-a", "/v1/chat/completions", "127.0.0.1");

        verify(mapper).updateById(ArgumentMatchers.argThat(
                (ApiCredential credential) -> credential.getLastUsedAt() != null));
        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "RELAY".equals(audit.getAction())));
    }

    @Test
    @DisplayName("更新：不传密钥（null/空白）时沿用原密文，版本不递增")
    void updateWithoutSecretKeepsCipher() {
        service.create(request(SECRET), "admin:1");
        String cipher = stored.getSecretCipher();
        String dek = stored.getDekCipher();

        ApiCredential unchanged = service.update(1L, request(null), "admin:1");

        assertThat(unchanged.getSecretCipher()).isEqualTo(cipher);
        assertThat(unchanged.getDekCipher()).isEqualTo(dek);
        assertThat(unchanged.getKeyVersion()).isEqualTo(1);
        service.changeStatus(1L, ApiCredential.STATUS_ACTIVE, "admin:1");
        assertThat(service.resolve(1L, "test-caller").secret()).isEqualTo(SECRET);

        ApiCredentialRequest blankSecret = request(SECRET);
        blankSecret.setSecret("   ");
        ApiCredential stillUnchanged = service.update(1L, blankSecret, "admin:1");
        assertThat(stillUnchanged.getSecretCipher()).isEqualTo(cipher);
        assertThat(stillUnchanged.getKeyVersion()).isEqualTo(1);
        verify(auditMapper, atLeastOnce()).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "UPDATE".equals(audit.getAction())
                        && audit.getDetail().contains("keyRotated=false")));
    }

    @Test
    @DisplayName("读取元数据：凭证不存在或已删除一律拒绝")
    void getMetaRejectsMissingOrDeleted() {
        service.create(request(SECRET), "admin:1");
        service.delete(1L, "admin:1");
        assertThatThrownBy(() -> service.getMeta(1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不存在或已删除");

        when(mapper.selectById(9L)).thenReturn(null);
        assertThatThrownBy(() -> service.getMeta(9L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不存在或已删除");
    }

    @Test
    @DisplayName("读取元数据：凭证存在且未删除时正常返回")
    void getMetaReturnsCredential() {
        service.create(request(SECRET), "admin:1");

        ApiCredential entity = service.getMeta(1L);

        assertThat(entity.getId()).isEqualTo(1L);
        assertThat(entity.getName()).isEqualTo("deepseek");
        assertThat(entity.getStatus()).isEqualTo(ApiCredential.STATUS_DISABLED);
    }

    @Test
    @DisplayName("状态切换：分别写 ENABLE / DISABLE 审计并留存操作人")
    void changeStatusWritesActionAudit() {
        service.create(request(SECRET), "admin:1");

        service.changeStatus(1L, ApiCredential.STATUS_ACTIVE, "admin:7");
        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "ENABLE".equals(audit.getAction())
                        && "admin:7".equals(audit.getOperator())));

        service.changeStatus(1L, ApiCredential.STATUS_DISABLED, "admin:7");
        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "DISABLE".equals(audit.getAction())
                        && "admin:7".equals(audit.getOperator())));
    }

    @Test
    @DisplayName("新增：provider/channel 缺省为 custom/llm，名称去首尾空白，备注空串落库")
    void createAppliesDefaultsAndTrims() {
        ApiCredentialRequest minimal = new ApiCredentialRequest();
        minimal.setName("  deepseek  ");
        minimal.setSecret(SECRET);

        ApiCredential entity = service.create(minimal, "admin:1");

        assertThat(entity.getName()).isEqualTo("deepseek");
        assertThat(entity.getProvider()).isEqualTo(ApiCredential.PROVIDER_CUSTOM);
        assertThat(entity.getChannel()).isEqualTo("llm");
        assertThat(entity.getRemark()).isEmpty();
    }

    @Test
    @DisplayName("中转解析：调用方白名单未命中一律拒绝")
    void resolveEnforcesCallerAllowlist() {
        ApiCredentialRequest req = request(SECRET);
        req.setAllowedCallers("agent-a, agent-b");
        service.create(req, "admin:1");
        service.changeStatus(1L, ApiCredential.STATUS_ACTIVE, "admin:1");

        assertThat(service.resolve(1L, "agent-a").secret()).isEqualTo(SECRET);
        assertThatThrownBy(() -> service.resolve(1L, "attacker"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.resolve(1L, null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("新增：明文 http 端点拒绝，防密钥明文外发")
    void createRejectsHttpEndpoint() {
        ApiCredentialRequest req = request(SECRET);
        req.setEndpoint("http://api.deepseek.com");
        assertThatThrownBy(() -> service.create(req, "admin:1"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(mapper, org.mockito.Mockito.never()).insert(ArgumentMatchers.any(ApiCredential.class));
    }

    @Test
    @DisplayName("中转审计：操作人带调用方标识，并记录来源 IP 与目标路径")
    void recordRelayTracesCallerAndSourceIp() {
        service.create(request(SECRET), "admin:1");

        service.recordRelay(1L, "agent-a", "/v1/chat/completions", "10.0.0.9");

        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "relay:agent-a".equals(audit.getOperator())
                        && "10.0.0.9".equals(audit.getSourceIp())
                        && "/v1/chat/completions".equals(audit.getRequestPath())));
    }

    @Test
    @DisplayName("健康探测结果：失败累加、成功清零")
    void probeResultTracksConsecutiveFailures() {
        service.create(request(SECRET), "admin:1");

        assertThat(service.registerProbeResult(1L, false)).isEqualTo(1);
        assertThat(service.registerProbeResult(1L, false)).isEqualTo(2);
        assertThat(service.registerProbeResult(1L, true)).isEqualTo(0);
    }

    @Test
    @DisplayName("存在性判断：含已删除凭证，避免种子凭证重复迁入")
    void existsAnyCountsDeleted() {
        when(mapper.selectCount(any())).thenReturn(0L);
        assertThat(service.existsAny()).isFalse();
        when(mapper.selectCount(any())).thenReturn(1L);
        assertThat(service.existsAny()).isTrue();
    }

    @Test
    @DisplayName("列表查询：排除已删除并按渠道过滤")
    void listExcludesDeletedAndFiltersByChannel() {
        ArgumentCaptor<LambdaQueryWrapper<ApiCredential>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        when(mapper.selectList(captor.capture())).thenReturn(List.of());

        service.list("llm");

        LambdaQueryWrapper<ApiCredential> wrapper = captor.getValue();
        assertThat(wrapper.getSqlSegment()).contains("status").contains("channel");
        assertThat(wrapper.getParamNameValuePairs().values()).contains("DELETED", "llm");
    }

    @Test
    @DisplayName("列表查询：渠道为空或空白时不追加渠道条件")
    void listWithoutChannelCondition() {
        ArgumentCaptor<LambdaQueryWrapper<ApiCredential>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        when(mapper.selectList(captor.capture())).thenReturn(List.of());

        service.list(null);
        assertThat(captor.getValue().getSqlSegment()).doesNotContain("channel");

        service.list("   ");
        assertThat(captor.getValue().getSqlSegment()).doesNotContain("channel");
    }
}
