package com.example.ylysh.service.impl;

import com.example.ylysh.security.vault.KeyVaultCrypto;
import com.example.ylysh.service.ApiCredentialService;
import com.example.ylysh.service.ApiCredentialService.ResolvedCredential;
import com.example.ylysh.service.CredentialRelayService.RelayResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpHeaders;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 密钥中转测试：校验 Authorization 注入、状态透传、路径拼接与异常路径。
 * <p>
 * 上游统一使用公网 https 端点（满足强制 https 与 SSRF 校验），真实网络由 mock HttpClient 承接，
 * 不接触真实第三方，密钥仅用于断言请求头是否被正确注入。
 */
class CredentialRelayServiceImplTest {

    /** 测试专用假密钥，禁止在测试中使用真实凭证 */
    private static final String SECRET = "sk-unittest-0000000000000000";
    private static final String KEK = "Y3JlYXJlLW1lZGNhcmUta2V5LWVuY3J5cHRpb24ta2V5LTEyMzQ1Ng==";
    /** 公网 https 端点，可被 requireHttps 解析且非内网地址 */
    private static final String UPSTREAM = "https://api.openai.com/v1";

    private ApiCredentialService credentialService;
    private CredentialRelayServiceImpl relayService;
    private HttpClient httpClient;

    @BeforeEach
    void setUp() {
        credentialService = mock(ApiCredentialService.class);
        relayService = new CredentialRelayServiceImpl(credentialService);
        httpClient = mock(HttpClient.class);
        ReflectionTestUtils.setField(relayService, "httpClient", httpClient);
    }

    private void givenCredential(Long id, String endpoint) {
        when(credentialService.resolve(id, "test-caller"))
                .thenReturn(new ResolvedCredential(id, endpoint, "deepseek-chat", SECRET));
    }

    @SuppressWarnings("unchecked")
    private void upstreamReturns(int status, String body) throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(response.headers()).thenReturn(HttpHeaders.of(
                Map.of("Content-Type", List.of("application/json")), (a, b) -> true));
        when(httpClient.send(any(HttpRequest.class),
                ArgumentMatchers.<HttpResponse.BodyHandler<String>>any())).thenReturn(response);
    }

    private HttpRequest captureSingleRequest() throws Exception {
        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(captor.capture(), any());
        return captor.getValue();
    }

    @Test
    @DisplayName("中转：调用上游时注入 Bearer 密钥并记录最近使用")
    void relayInjectsAuthorizationAndRecordsUsage() throws Exception {
        givenCredential(1L, UPSTREAM);
        upstreamReturns(200, "{\"choices\":[]}");

        RelayResponse response =
                relayService.relay(1L, "test-caller", "/chat/completions", null, "{\"a\":1}", "127.0.0.1");

        assertThat(response.status()).isEqualTo(200);
        HttpRequest request = captureSingleRequest();
        assertThat(request.uri().toString()).isEqualTo(UPSTREAM + "/chat/completions");
        assertThat(request.headers().firstValue("Authorization")).contains("Bearer " + SECRET);
        verify(credentialService).recordRelay(1L, "test-caller", "/chat/completions", "127.0.0.1");
    }

    @Test
    @DisplayName("中转：上游 4xx/5xx 原样透传")
    void relayPassesThroughUpstreamErrorStatus() throws Exception {
        givenCredential(2L, UPSTREAM);
        upstreamReturns(429, "{\"error\":\"rate limited\"}");

        RelayResponse response =
                relayService.relay(2L, "test-caller", "/chat/completions", "POST", "body", "127.0.0.1");

        assertThat(response.status()).isEqualTo(429);
        assertThat(response.body()).contains("rate limited");
    }

    @Test
    @DisplayName("中转：未配置接口地址直接拒绝")
    void relayRejectsBlankEndpoint() {
        givenCredential(3L, "  ");

        assertThatThrownBy(() -> relayService.relay(3L, "test-caller", "/chat/completions", "POST", "body",
                "127.0.0.1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未配置接口地址");
    }

    @Test
    @DisplayName("中转：上游不可达时抛异常，不泄露密钥明文")
    void relayFailsWhenUpstreamUnreachable() throws Exception {
        givenCredential(4L, UPSTREAM);
        when(httpClient.send(any(HttpRequest.class),
                ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenThrow(new ConnectException("connection refused"));

        assertThatThrownBy(() -> relayService.relay(4L, "test-caller", "/chat/completions", "POST", "body",
                "127.0.0.1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(SECRET);
    }

    @Test
    @DisplayName("中转：凭证解析失败时直接抛出，不发起上游调用")
    void relayPropagatesResolveFailure() throws Exception {
        when(credentialService.resolve(5L, "test-caller"))
                .thenThrow(new IllegalArgumentException("凭证不存在或已删除：5"));

        assertThatThrownBy(() -> relayService.relay(5L, "test-caller", "/chat/completions", "POST", "body",
                "127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("凭证不存在");

        verify(httpClient, never()).send(any(HttpRequest.class),
                ArgumentMatchers.<HttpResponse.BodyHandler<String>>any());
    }

    @Test
    @DisplayName("中转：端点带尾斜杠时路径拼接不产生双斜杠")
    void relayJoinsTrailingSlashEndpoint() throws Exception {
        givenCredential(6L, UPSTREAM + "/");
        upstreamReturns(200, "ok");

        RelayResponse response =
                relayService.relay(6L, "test-caller", "/chat/completions", "POST", "body", "127.0.0.1");

        assertThat(response.status()).isEqualTo(200);
        assertThat(captureSingleRequest().uri().toString()).isEqualTo(UPSTREAM + "/chat/completions");
    }

    @Test
    @DisplayName("中转：空正文时不注入 Content-Type，避免误标请求体")
    void relayWithoutBodyOmitsContentType() throws Exception {
        givenCredential(7L, UPSTREAM);
        upstreamReturns(200, "ok");

        RelayResponse response =
                relayService.relay(7L, "test-caller", "/models", "POST", "   ", "127.0.0.1");

        assertThat(response.status()).isEqualTo(200);
        assertThat(captureSingleRequest().headers().firstValue("Content-Type")).isEmpty();
    }
}
