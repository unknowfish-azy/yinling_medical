package com.example.ylysh.security.kms;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KMS Provider 与本地模拟 KMS 网关的联调测试。
 * 覆盖成功、缓存、过期、失效、404、非法 JSON、空值、非法名称、超时与配置校验。
 */
class KmsSecretProviderTest {

    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> secretValue = new AtomicReference<>("v1");
    private final AtomicReference<String> authorization = new AtomicReference<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("正常：读取密钥并携带 Bearer Token")
    void shouldReadSecret() {
        KmsSecretProvider provider = provider(Duration.ofMillis(500), Duration.ofSeconds(1));

        assertEquals("v1", provider.getSecret("yinling/prod/jwt-secret"));
        assertEquals(1, requests.get());
        assertEquals("Bearer test-token", authorization.get());
    }

    @Test
    @DisplayName("缓存：TTL 内重复读取不重复请求")
    void shouldCacheWithinTtl() {
        KmsSecretProvider provider = provider(Duration.ofMillis(500), Duration.ofSeconds(1));

        provider.getSecret("yinling/prod/jwt-secret");
        provider.getSecret("yinling/prod/jwt-secret");

        assertEquals(1, requests.get());
    }

    @Test
    @DisplayName("缓存过期：TTL 后重新读取")
    void shouldRefreshAfterTtl() throws Exception {
        KmsSecretProvider provider = provider(Duration.ofMillis(500), Duration.ofMillis(40));

        assertEquals("v1", provider.getSecret("yinling/prod/jwt-secret"));
        secretValue.set("v2");
        Thread.sleep(80);
        assertEquals("v2", provider.getSecret("yinling/prod/jwt-secret"));
        assertEquals(2, requests.get());
    }

    @Test
    @DisplayName("主动失效：轮换后立即读取新值")
    void shouldInvalidateCache() {
        KmsSecretProvider provider = provider(Duration.ofMillis(500), Duration.ofSeconds(1));

        assertEquals("v1", provider.getSecret("yinling/prod/jwt-secret"));
        secretValue.set("v2");
        provider.invalidate("yinling/prod/jwt-secret");

        assertEquals("v2", provider.getSecret("yinling/prod/jwt-secret"));
        assertEquals(2, requests.get());
    }

    @Test
    @DisplayName("异常：404 返回 KmsSecretException")
    void shouldFailOnNotFound() {
        KmsSecretProvider provider = provider(Duration.ofMillis(500), Duration.ofSeconds(1));

        KmsSecretException error = assertThrows(KmsSecretException.class,
                () -> provider.getSecret("missing"));
        assertEquals(404, error.statusCode());
        assertTrue(error.getMessage().contains("missing"));
    }

    @Test
    @DisplayName("异常：非法 JSON 返回 KmsSecretException")
    void shouldFailOnInvalidJson() {
        KmsSecretProvider provider = provider(Duration.ofMillis(500), Duration.ofSeconds(1));

        assertThrows(KmsSecretException.class, () -> provider.getSecret("bad-json"));
    }

    @Test
    @DisplayName("异常：空密钥值返回 KmsSecretException")
    void shouldFailOnEmptyValue() {
        KmsSecretProvider provider = provider(Duration.ofMillis(500), Duration.ofSeconds(1));

        assertThrows(KmsSecretException.class, () -> provider.getSecret("empty"));
    }

    @Test
    @DisplayName("异常：非法密钥名称不发起请求")
    void shouldRejectInvalidName() {
        KmsSecretProvider provider = provider(Duration.ofMillis(500), Duration.ofSeconds(1));

        assertThrows(KmsSecretException.class, () -> provider.getSecret(null));
        assertThrows(KmsSecretException.class, () -> provider.getSecret(""));
        assertThrows(KmsSecretException.class, () -> provider.getSecret("../etc/passwd"));
        assertThrows(KmsSecretException.class, () -> provider.getSecret("a?b"));
        assertEquals(0, requests.get());
    }

    @Test
    @DisplayName("异常：请求超时返回 KmsSecretException")
    void shouldFailOnTimeout() {
        KmsSecretProvider provider = provider(Duration.ofMillis(50), Duration.ofSeconds(1));

        KmsSecretException error = assertThrows(KmsSecretException.class,
                () -> provider.getSecret("slow"));
        assertTrue(error.getMessage().contains("KMS 请求失败"));
    }

    @Test
    @DisplayName("配置：endpoint 为空时构造失败")
    void shouldRejectBlankEndpoint() {
        KmsSecretProperties properties = new KmsSecretProperties();
        properties.setEndpoint(" ");
        assertThrows(IllegalArgumentException.class, () -> new KmsSecretProvider(properties));
    }

    private KmsSecretProvider provider(Duration timeout, Duration ttl) {
        KmsSecretProperties properties = new KmsSecretProperties();
        properties.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        properties.setToken("test-token");
        properties.setTimeout(timeout);
        properties.setCacheTtl(ttl);
        return new KmsSecretProvider(properties);
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        String path = exchange.getRequestURI().getPath();
        if (path.endsWith("/missing")) {
            respond(exchange, 404, "{\"error\":\"not found\"}");
            return;
        }
        if (path.endsWith("/bad-json")) {
            respond(exchange, 200, "not-json");
            return;
        }
        if (path.endsWith("/empty")) {
            respond(exchange, 200, "{\"value\":\"\"}");
            return;
        }
        if (path.endsWith("/slow")) {
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "{\"value\":\"slow\"}");
            return;
        }
        respond(exchange, 200,
                new ObjectMapper().writeValueAsString(java.util.Map.of("value", secretValue.get())));
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}