package com.example.ylysh.service;

import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.dto.ApiCredentialTestResult;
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
import org.springframework.test.util.ReflectionTestUtils;

import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpHeaders;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 连接测试（V-05）：OpenAI 兼容探测、404 回退 Anthropic、失败审计与空地址分支。
 * <p>
 * 上游统一使用公网 https 端点（满足强制 https 与 SSRF 校验），真实网络由 mock HttpClient 承接，
 * 不接触真实第三方，测试密钥仅用于断言请求头注入。
 */
class ApiCredentialConnectionTest {

    /** 测试专用假密钥，禁止在测试中使用真实凭证 */
    private static final String SECRET = "sk-unittest-0000000000000000";
    private static final String KEK = Base64.getEncoder().encodeToString(new byte[32]);
    /** 公网 https 端点，可被 requireHttps 解析且非内网地址 */
    private static final String UPSTREAM = "https://api.openai.com/v1";

    private ApiCredentialMapper mapper;
    private ApiCredentialAuditMapper auditMapper;
    private ApiCredentialServiceImpl service;
    private HttpClient httpClient;
    private final AtomicReference<ApiCredential> saved = new AtomicReference<>();
    private final AtomicReference<String> chatAuthorization = new AtomicReference<>();
    private final AtomicReference<String> messagesApiKey = new AtomicReference<>();
    private int chatStatus = 200;
    private int messagesStatus = 200;

    @BeforeEach
    void setUp() throws Exception {
        mapper = mock(ApiCredentialMapper.class);
        auditMapper = mock(ApiCredentialAuditMapper.class);
        service = new ApiCredentialServiceImpl(mapper, auditMapper, new KeyVaultCrypto(KEK));
        httpClient = mock(HttpClient.class);
        ReflectionTestUtils.setField(service, "httpClient", httpClient);
        stubUpstream();
        when(mapper.insert(any(ApiCredential.class))).thenAnswer(invocation -> {
            ApiCredential entity = invocation.getArgument(0);
            entity.setId(1L);
            saved.set(entity);
            return 1;
        });
        when(mapper.updateById(any(ApiCredential.class))).thenReturn(1);
        when(mapper.selectById(1L)).thenAnswer(invocation -> saved.get());
    }

    /** 上游 stub：按请求路径记录注入头并返回对应状态码 */
    @SuppressWarnings("unchecked")
    private void stubUpstream() throws Exception {
        when(httpClient.send(any(HttpRequest.class),
                ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenAnswer(invocation -> {
                    HttpRequest request = invocation.getArgument(0);
                    String path = request.uri().getPath();
                    int status = 404;
                    if (path.endsWith("/chat/completions")) {
                        chatAuthorization.set(request.headers().firstValue("Authorization").orElse(null));
                        status = chatStatus;
                    } else if (path.endsWith("/messages")) {
                        messagesApiKey.set(request.headers().firstValue("x-api-key").orElse(null));
                        status = messagesStatus;
                    }
                    HttpResponse<String> response = mock(HttpResponse.class);
                    when(response.statusCode()).thenReturn(status);
                    when(response.body()).thenReturn("{\"ok\":true}");
                    when(response.headers()).thenReturn(HttpHeaders.of(
                            Map.of("Content-Type", List.of("application/json")), (a, b) -> true));
                    return response;
                });
    }

    private void createActive(String endpoint) {
        ApiCredentialRequest request = new ApiCredentialRequest();
        request.setName("deepseek");
        request.setChannel("llm");
        request.setEndpoint(endpoint);
        request.setModel("deepseek-chat");
        request.setSecret(SECRET);
        service.create(request, "admin:1");
        service.changeStatus(1L, ApiCredential.STATUS_ACTIVE, "admin:1");
    }

    @Test
    @DisplayName("连通：走 /chat/completions，注入 Bearer，审计记 TEST/SUCCESS")
    void testSuccessUsesChatCompletions() {
        createActive(UPSTREAM);

        ApiCredentialTestResult result = service.test(1L, "admin:1");

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getHttpStatus()).isEqualTo(200);
        assertThat(result.getMessage()).contains("chat/completions");
        assertThat(chatAuthorization.get()).isEqualTo("Bearer " + SECRET);
        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "TEST".equals(audit.getAction())
                        && "SUCCESS".equals(audit.getResult())
                        && audit.getDetail().contains("endpoint=")));
    }

    @Test
    @DisplayName("回退：chat 404 时改走 /messages，用 x-api-key 注入")
    void testFallsBackToMessagesOn404() {
        chatStatus = 404;
        messagesStatus = 200;
        createActive(UPSTREAM);

        ApiCredentialTestResult result = service.test(1L, "admin:1");

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMessage()).contains("messages");
        assertThat(messagesApiKey.get()).isEqualTo(SECRET);
    }

    @Test
    @DisplayName("失败：非 2xx 记 TEST/FAIL 审计")
    void testFailureRecordsAudit() {
        chatStatus = 401;
        createActive(UPSTREAM);

        ApiCredentialTestResult result = service.test(1L, "admin:1");

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getHttpStatus()).isEqualTo(401);
        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "TEST".equals(audit.getAction())
                        && "FAIL".equals(audit.getResult())));
    }

    @Test
    @DisplayName("未配置接口地址：直接失败，不发起网络调用")
    void testBlankEndpointFailsWithoutHttp() {
        createActive(null);

        ApiCredentialTestResult result = service.test(1L, "admin:1");

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).contains("未配置接口地址");
    }

    @Test
    @DisplayName("回退仍失败：chat 404 后 messages 非 2xx，整体失败且回退结果被保留")
    void fallbackFailureReportsChatStatus() {
        chatStatus = 404;
        messagesStatus = 401;
        createActive(UPSTREAM);

        ApiCredentialTestResult result = service.test(1L, "admin:1");

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getHttpStatus()).isEqualTo(404);
        assertThat(result.getMessage()).contains("chat/completions 返回 404");
        assertThat(messagesApiKey.get()).isEqualTo(SECRET);
    }

    @Test
    @DisplayName("不回退：chat 返回 500（非 404）时不再探测 messages")
    void non404ErrorDoesNotFallback() {
        chatStatus = 500;
        createActive(UPSTREAM);

        ApiCredentialTestResult result = service.test(1L, "admin:1");

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getHttpStatus()).isEqualTo(500);
        assertThat(messagesApiKey.get()).isNull();
    }

    @Test
    @DisplayName("禁用凭证：resolve 拒绝，连接测试直接抛异常")
    void disabledCredentialRejectsTest() {
        ApiCredentialRequest request = new ApiCredentialRequest();
        request.setName("deepseek");
        request.setChannel("llm");
        request.setEndpoint(UPSTREAM);
        request.setModel("deepseek-chat");
        request.setSecret(SECRET);
        service.create(request, "admin:1");

        assertThatThrownBy(() -> service.test(1L, "admin:1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("禁用");
    }

    @Test
    @DisplayName("上游不可达：返回失败结果而非抛异常，并记 TEST/FAIL 审计")
    void unreachableUpstreamReturnsFailure() throws Exception {
        when(httpClient.send(any(HttpRequest.class),
                ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenThrow(new ConnectException("connection refused"));
        createActive(UPSTREAM);

        ApiCredentialTestResult result = service.test(1L, "admin:1");

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getHttpStatus()).isZero();
        assertThat(result.getMessage()).contains("连接失败");
        verify(auditMapper).insert(ArgumentMatchers.argThat(
                (ApiCredentialAudit audit) -> "TEST".equals(audit.getAction())
                        && "FAIL".equals(audit.getResult())));
    }

    @Test
    @DisplayName("端点带尾斜杠：拼接探测路径不产生双斜杠")
    void trailingSlashEndpointJoinsOnce() {
        createActive(UPSTREAM + "/");

        ApiCredentialTestResult result = service.test(1L, "admin:1");

        assertThat(result.isSuccess()).isTrue();
        assertThat(chatAuthorization.get()).isEqualTo("Bearer " + SECRET);
    }
}
