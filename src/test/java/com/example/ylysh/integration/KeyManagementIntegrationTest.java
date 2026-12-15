package com.example.ylysh.integration;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.controller.CredentialAdminController;
import com.example.ylysh.controller.CredentialRelayController;
import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.entity.ApiCredentialAudit;
import com.example.ylysh.mapper.ApiCredentialAuditMapper;
import com.example.ylysh.mapper.ApiCredentialMapper;
import com.example.ylysh.security.vault.KeyVaultCrypto;
import com.example.ylysh.dto.ApiCredentialTestResult;
import com.example.ylysh.service.impl.ApiCredentialServiceImpl;
import com.example.ylysh.service.impl.CredentialRelayServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpHeaders;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 密钥管理集成测试：真实加密层 + 服务层 + 中转层 + 控制器协同，
 * 持久化用内存态模拟，上游用 mock HttpClient 承接，覆盖正常流程、异常场景与边界条件。
 * <p>
 * 不使用真实第三方密钥，密钥仅为测试假值；上游统一为公网 https 端点，满足强制 https 与 SSRF 校验。
 */
class KeyManagementIntegrationTest {

    /** 测试专用假密钥，禁止在测试中使用真实凭证 */
    private static final String SECRET = "sk-unittest-0000000000000000";
    private static final String ROTATED = "sk-unittest-rotated-00000000";
    private static final String KEK = Base64.getEncoder().encodeToString(new byte[32]);
    /** 公网 https 端点，可被 requireHttps 解析且非内网地址 */
    private static final String UPSTREAM = "https://api.openai.com/v1";

    private ApiCredentialMapper mapper;
    private ApiCredentialAuditMapper auditMapper;
    private ApiCredentialServiceImpl credentialService;
    private CredentialRelayServiceImpl relayService;
    private CredentialAdminController adminController;
    private CredentialRelayController relayController;
    private HttpClient httpClient;
    private final AtomicInteger upstreamStatus = new AtomicInteger(200);
    private final AtomicReference<String> upstreamAuthorization = new AtomicReference<>();

    private final Map<Long, ApiCredential> store = new HashMap<>();
    private final List<ApiCredentialAudit> audits = new ArrayList<>();
    private final AtomicLong idGen = new AtomicLong();

    @BeforeEach
    void setUp() throws Exception {
        mapper = mock(ApiCredentialMapper.class);
        auditMapper = mock(ApiCredentialAuditMapper.class);

        when(mapper.insert(any(ApiCredential.class))).thenAnswer(invocation -> {
            ApiCredential entity = invocation.getArgument(0);
            entity.setId(idGen.incrementAndGet());
            store.put(entity.getId(), entity);
            return 1;
        });
        when(mapper.updateById(any(ApiCredential.class))).thenAnswer(invocation -> {
            ApiCredential entity = invocation.getArgument(0);
            store.put(entity.getId(), entity);
            return 1;
        });
        when(mapper.selectById(anyLong())).thenAnswer(invocation -> store.get(invocation.getArgument(0)));
        when(mapper.selectList(any())).thenAnswer(invocation -> new ArrayList<>(store.values()));
        when(auditMapper.insert(any(ApiCredentialAudit.class))).thenAnswer(invocation -> {
            audits.add(invocation.getArgument(0));
            return 1;
        });

        httpClient = mock(HttpClient.class);
        stubUpstream();

        credentialService = new ApiCredentialServiceImpl(mapper, auditMapper, new KeyVaultCrypto(KEK));
        ReflectionTestUtils.setField(credentialService, "httpClient", httpClient);
        relayService = new CredentialRelayServiceImpl(credentialService);
        ReflectionTestUtils.setField(relayService, "httpClient", httpClient);
        adminController = new CredentialAdminController(credentialService);
        relayController = new CredentialRelayController(relayService);

        UserContext.setUserId(1L);
        UserContext.setRole(UserContext.ROLE_ADMIN);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    /** 上游 stub：记录 Authorization 头并按当前状态码返回响应 */
    @SuppressWarnings("unchecked")
    private void stubUpstream() throws Exception {
        when(httpClient.send(any(HttpRequest.class),
                ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenAnswer(invocation -> {
                    HttpRequest request = invocation.getArgument(0);
                    upstreamAuthorization.set(request.headers().firstValue("Authorization").orElse(null));
                    HttpResponse<String> response = mock(HttpResponse.class);
                    when(response.statusCode()).thenReturn(upstreamStatus.get());
                    when(response.body()).thenReturn("{\"ok\":true}");
                    when(response.headers()).thenReturn(HttpHeaders.of(
                            Map.of("Content-Type", List.of("application/json")), (a, b) -> true));
                    return response;
                });
    }

    private ApiCredentialRequest request(String name, String endpoint, String model, String secret) {
        ApiCredentialRequest request = new ApiCredentialRequest();
        request.setName(name);
        request.setChannel("llm");
        request.setEndpoint(endpoint);
        request.setModel(model);
        request.setSecret(secret);
        return request;
    }

    private Long createEnabled(String endpoint) {
        Long id = adminController.create(request("deepseek", endpoint, "deepseek-chat", SECRET)).getData().getId();
        adminController.changeStatus(id, status(ApiCredential.STATUS_ACTIVE));
        return id;
    }

    private CredentialAdminController.StatusRequest status(String value) {
        CredentialAdminController.StatusRequest status = new CredentialAdminController.StatusRequest();
        status.setStatus(value);
        return status;
    }

    private CredentialRelayController.RelayRequest relayRequest(Long id, String path) {
        CredentialRelayController.RelayRequest relay = new CredentialRelayController.RelayRequest();
        relay.setCredentialId(id);
        relay.setPath(path);
        relay.setBody("{}");
        return relay;
    }

    @Test
    @DisplayName("正常流程：录入→启用→连接测试→中转，全链路审计")
    void happyPathThroughRelay() {
        Long id = adminController.create(request("deepseek", UPSTREAM, "deepseek-chat", SECRET))
                .getData().getId();
        adminController.changeStatus(id, status(ApiCredential.STATUS_ACTIVE));

        ApiCredentialTestResult testResult = adminController.test(id).getData();
        assertThat(testResult.isSuccess()).isTrue();
        assertThat(upstreamAuthorization.get()).isEqualTo("Bearer " + SECRET);

        ResponseEntity<String> response =
                relayController.proxy(relayRequest(id, "/chat/completions"), new MockHttpServletRequest());

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("ok");
        assertThat(upstreamAuthorization.get()).isEqualTo("Bearer " + SECRET);
        assertThat(audits).extracting(ApiCredentialAudit::getAction)
                .contains("CREATE", "TEST", "ENABLE", "RELAY");
    }

    @Test
    @DisplayName("异常场景：禁用凭证后中转被拒绝")
    void disabledCredentialCannotRelay() {
        Long id = createEnabled(UPSTREAM);

        adminController.changeStatus(id, status(ApiCredential.STATUS_DISABLED));

        assertThatThrownBy(() -> relayController.proxy(relayRequest(id, "/chat/completions"),
                new MockHttpServletRequest()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("已禁用");
    }

    @Test
    @DisplayName("异常场景：上游 500 状态原样透传")
    void upstreamErrorStatusPassesThrough() {
        upstreamStatus.set(500);
        Long id = createEnabled(UPSTREAM);

        ResponseEntity<String> response =
                relayController.proxy(relayRequest(id, "/chat/completions"), new MockHttpServletRequest());

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody()).contains("ok");
    }

    @Test
    @DisplayName("异常场景：删除后密文擦除且中转失败")
    void deleteErasesAndBlocksRelay() {
        Long id = createEnabled(UPSTREAM);

        adminController.delete(id);

        ApiCredential deleted = store.get(id);
        assertThat(deleted.getStatus()).isEqualTo(ApiCredential.STATUS_DELETED);
        assertThat(deleted.getDekCipher()).isEmpty();
        assertThat(deleted.getSecretCipher()).isEmpty();
        assertThat(deleted.getSecretMask()).isEmpty();
        assertThatThrownBy(() -> relayController.proxy(relayRequest(id, "/chat/completions"),
                new MockHttpServletRequest()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已删除");
    }

    @Test
    @DisplayName("边界条件：空密钥录入被拒绝，不落库不留痕")
    void blankSecretRejected() {
        assertThatThrownBy(() -> adminController.create(
                request("bad", "https://api.example.com", "m", " ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("密钥");
        assertThat(store).isEmpty();
        assertThat(audits).isEmpty();
    }

    @Test
    @DisplayName("边界条件：轮换密钥递增版本，且新密钥生效")
    void keyRotationIncrementsVersion() {
        Long id = createEnabled(UPSTREAM);

        ApiCredentialRequest rotation = request("deepseek", UPSTREAM, "deepseek-chat", ROTATED);
        ApiCredential updated = adminController.update(id, rotation).getData();

        assertThat(updated.getKeyVersion()).isEqualTo(2);
        relayController.proxy(relayRequest(id, "/chat/completions"), new MockHttpServletRequest());
        assertThat(upstreamAuthorization.get()).isEqualTo("Bearer " + ROTATED);
    }

    @Test
    @DisplayName("边界条件：未配置地址的连接测试失败但不抛异常")
    void blankEndpointTestFailsGracefully() {
        Long id = adminController.create(request("bad", "  ", "m", SECRET)).getData().getId();
        adminController.changeStatus(id, status(ApiCredential.STATUS_ACTIVE));

        ApiCredentialTestResult result = adminController.test(id).getData();

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).contains("未配置接口地址");
    }
}
