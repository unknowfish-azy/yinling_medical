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
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 * 持久化用内存态模拟，上游用本地 stub，覆盖正常流程、异常场景与边界条件。
 * <p>
 * 不使用真实第三方密钥，密钥仅为测试假值。
 */
class KeyManagementIntegrationTest {

    /** 测试专用假密钥，禁止在测试中使用真实凭证 */
    private static final String SECRET = "sk-unittest-0000000000000000";
    private static final String ROTATED = "sk-unittest-rotated-00000000";
    private static final String KEK = Base64.getEncoder().encodeToString(new byte[32]);

    private ApiCredentialMapper mapper;
    private ApiCredentialAuditMapper auditMapper;
    private ApiCredentialServiceImpl credentialService;
    private CredentialRelayServiceImpl relayService;
    private CredentialAdminController adminController;
    private CredentialRelayController relayController;
    private HttpServer upstream;
    private int upstreamStatus = 200;

    private final Map<Long, ApiCredential> store = new HashMap<>();
    private final List<ApiCredentialAudit> audits = new ArrayList<>();
    private final AtomicLong idGen = new AtomicLong();
    private final AtomicReference<String> upstreamAuthorization = new AtomicReference<>();

    @BeforeEach
    void setUp() {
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

        credentialService = new ApiCredentialServiceImpl(mapper, auditMapper, new KeyVaultCrypto(KEK));
        relayService = new CredentialRelayServiceImpl(credentialService);
        adminController = new CredentialAdminController(credentialService);
        relayController = new CredentialRelayController(relayService);

        UserContext.setUserId(1L);
        UserContext.setRole(UserContext.ROLE_ADMIN);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
        if (upstream != null) {
            upstream.stop(0);
        }
    }

    private void startUpstream() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            upstreamAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(upstreamStatus, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        upstream.start();
    }

    private String upstreamBase() {
        return "http://127.0.0.1:" + upstream.getAddress().getPort() + "/v1";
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
    void happyPathThroughRelay() throws Exception {
        startUpstream();
        Long id = adminController.create(request("deepseek", upstreamBase(), "deepseek-chat", SECRET))
                .getData().getId();
        adminController.changeStatus(id, status(ApiCredential.STATUS_ACTIVE));

        ApiCredentialTestResult testResult = adminController.test(id).getData();
        assertThat(testResult.isSuccess()).isTrue();
        assertThat(upstreamAuthorization.get()).isEqualTo("Bearer " + SECRET);

        ResponseEntity<String> response = relayController.proxy(relayRequest(id, "/chat/completions"));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("ok");
        assertThat(upstreamAuthorization.get()).isEqualTo("Bearer " + SECRET);
        assertThat(audits).extracting(ApiCredentialAudit::getAction)
                .contains("CREATE", "TEST", "ENABLE", "RELAY");
    }

    @Test
    @DisplayName("异常场景：禁用凭证后中转被拒绝")
    void disabledCredentialCannotRelay() throws Exception {
        startUpstream();
        Long id = createEnabled(upstreamBase());

        adminController.changeStatus(id, status(ApiCredential.STATUS_DISABLED));

        assertThatThrownBy(() -> relayController.proxy(relayRequest(id, "/chat/completions")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("已禁用");
    }

    @Test
    @DisplayName("异常场景：上游 500 状态原样透传")
    void upstreamErrorStatusPassesThrough() throws Exception {
        startUpstream();
        upstreamStatus = 500;
        Long id = createEnabled(upstreamBase());

        ResponseEntity<String> response = relayController.proxy(relayRequest(id, "/chat/completions"));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody()).contains("ok");
    }

    @Test
    @DisplayName("异常场景：删除后密文擦除且中转失败")
    void deleteErasesAndBlocksRelay() throws Exception {
        startUpstream();
        Long id = createEnabled(upstreamBase());

        adminController.delete(id);

        ApiCredential deleted = store.get(id);
        assertThat(deleted.getStatus()).isEqualTo(ApiCredential.STATUS_DELETED);
        assertThat(deleted.getDekCipher()).isEmpty();
        assertThat(deleted.getSecretCipher()).isEmpty();
        assertThat(deleted.getSecretMask()).isEmpty();
        assertThatThrownBy(() -> relayController.proxy(relayRequest(id, "/chat/completions")))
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
    void keyRotationIncrementsVersion() throws Exception {
        startUpstream();
        Long id = createEnabled(upstreamBase());

        ApiCredentialRequest rotation = request("deepseek", upstreamBase(), "deepseek-chat", ROTATED);
        ApiCredential updated = adminController.update(id, rotation).getData();

        assertThat(updated.getKeyVersion()).isEqualTo(2);
        relayController.proxy(relayRequest(id, "/chat/completions"));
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
