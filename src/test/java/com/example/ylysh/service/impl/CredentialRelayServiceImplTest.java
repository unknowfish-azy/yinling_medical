package com.example.ylysh.service.impl;

import com.example.ylysh.service.ApiCredentialService;
import com.example.ylysh.service.ApiCredentialService.ResolvedCredential;
import com.example.ylysh.service.CredentialRelayService.RelayResponse;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 密钥中转测试：本地 stub 上游校验 Authorization 注入、状态透传与异常路径。
 * <p>
 * 不接触真实第三方，密钥仅用于断言请求头是否被正确注入。
 */
class CredentialRelayServiceImplTest {

    /** 测试专用假密钥，禁止在测试中使用真实凭证 */
    private static final String SECRET = "sk-unittest-0000000000000000";

    private ApiCredentialService credentialService;
    private CredentialRelayServiceImpl relayService;
    private HttpServer server;
    private final List<String> authorizationHeaders = new ArrayList<>();
    private final List<String> methods = new ArrayList<>();
    private final List<String> paths = new ArrayList<>();
    private final List<String> contentTypeHeaders = new ArrayList<>();

    @BeforeEach
    void setUp() {
        credentialService = mock(ApiCredentialService.class);
        relayService = new CredentialRelayServiceImpl(credentialService);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String startServer(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            authorizationHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
            methods.add(exchange.getRequestMethod());
            paths.add(exchange.getRequestURI().getPath());
            contentTypeHeaders.add(exchange.getRequestHeaders().getFirst(HttpHeaders.CONTENT_TYPE));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    private void givenCredential(Long id, String endpoint) {
        when(credentialService.resolve(id))
                .thenReturn(new ResolvedCredential(id, endpoint, "deepseek-chat", SECRET));
    }

    @Test
    @DisplayName("中转：注入 Bearer 密钥、默认 POST、路径拼接正确，并记录调用")
    void relayInjectsAuthorizationAndRecordsUsage() throws Exception {
        String base = startServer(200, "{\"ok\":true}");
        givenCredential(1L, base);

        RelayResponse response = relayService.relay(1L, "chat/completions", null, "{\"a\":1}");

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).contains("ok");
        assertThat(response.contentType()).contains("application/json");
        assertThat(authorizationHeaders).containsExactly("Bearer " + SECRET);
        assertThat(methods).containsExactly("POST");
        assertThat(paths).containsExactly("/v1/chat/completions");
        assertThat(contentTypeHeaders).containsExactly("application/json");
        verify(credentialService).recordRelay(1L);
    }

    @Test
    @DisplayName("中转：上游错误状态原样透传，不吞状态")
    void relayPassesThroughUpstreamErrorStatus() throws Exception {
        String base = startServer(401, "{\"error\":\"unauthorized\"}");
        givenCredential(2L, base);

        RelayResponse response = relayService.relay(2L, "/messages", "POST", "body");

        assertThat(response.status()).isEqualTo(401);
        assertThat(response.body()).contains("unauthorized");
    }

    @Test
    @DisplayName("中转：未配置接口地址直接拒绝")
    void relayRejectsBlankEndpoint() {
        givenCredential(3L, "  ");

        assertThatThrownBy(() -> relayService.relay(3L, "/chat/completions", "POST", "body"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未配置接口地址");
    }

    @Test
    @DisplayName("中转：上游不可达时抛异常，不泄露密钥明文")
    void relayFailsWhenUpstreamUnreachable() throws Exception {
        String base = startServer(200, "ok");
        int port = server.getAddress().getPort();
        server.stop(0);
        server = null;
        givenCredential(4L, "http://127.0.0.1:" + port + "/v1");

        assertThatThrownBy(() -> relayService.relay(4L, "/chat/completions", "POST", "body"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(SECRET);
    }

    @Test
    @DisplayName("中转：凭证解析失败时直接抛出，不发起上游调用")
    void relayPropagatesResolveFailure() {
        when(credentialService.resolve(5L))
                .thenThrow(new IllegalArgumentException("凭证不存在或已删除：5"));

        assertThatThrownBy(() -> relayService.relay(5L, "/chat/completions", "POST", "body"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("凭证不存在");

        assertThat(authorizationHeaders).isEmpty();
    }

    @Test
    @DisplayName("中转：端点带尾斜杠时路径拼接不产生双斜杠")
    void relayJoinsTrailingSlashEndpoint() throws Exception {
        String base = startServer(200, "ok") + "/";
        givenCredential(6L, base);

        RelayResponse response = relayService.relay(6L, "chat/completions", "POST", "body");

        assertThat(response.status()).isEqualTo(200);
        assertThat(paths).containsExactly("/v1/chat/completions");
    }

    @Test
    @DisplayName("中转：显式方法大小写归一化，路径自动补齐前导斜杠")
    void relayNormalizesMethodAndPath() throws Exception {
        String base = startServer(200, "ok");
        givenCredential(7L, base);

        RelayResponse response = relayService.relay(7L, "models", "get", null);

        assertThat(response.status()).isEqualTo(200);
        assertThat(methods).containsExactly("GET");
        assertThat(paths).containsExactly("/v1/models");
    }

    @Test
    @DisplayName("中转：空正文时不注入 Content-Type，避免误标请求体")
    void relayWithoutBodyOmitsContentType() throws Exception {
        String base = startServer(200, "ok");
        givenCredential(8L, base);

        RelayResponse response = relayService.relay(8L, "/models", "POST", "   ");

        assertThat(response.status()).isEqualTo(200);
        assertThat(methods).containsExactly("POST");
        assertThat(contentTypeHeaders).containsExactly((String) null);
    }
}
