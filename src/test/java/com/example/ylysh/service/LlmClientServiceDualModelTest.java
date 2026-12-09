package com.example.ylysh.service;

import com.example.ylysh.common.Result;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 双模型路由、轻量模型回退主模型、端点故障切换与 /llm/status 结构验证。 */
class LlmClientServiceDualModelTest {

    private final List<HttpServer> servers = new ArrayList<>();

    @AfterEach
    void stopServers() {
        servers.forEach(server -> server.stop(0));
        servers.clear();
    }

    @Test
    void lightModelFailureFallsBackToPrimaryModel() throws Exception {
        // 轻量模型返回 500，主模型返回 200
        String baseUrl = startServer(true);

        LlmProperties properties = properties(baseUrl);
        properties.setModel("llama3.1:8b");
        properties.setLightModel("qwen3:1.7b");
        LlmClientService service = new LlmClientService(new ObjectMapper(), properties);

        LlmClientService.ChatResult result = service.chat(messages(), List.of(), 0.1, true);

        assertEquals("primary-ok", result.content(), "轻量模型失败后应回退主模型并返回主模型内容");
        Map<String, Object> status = service.status();
        Map<?, ?> routing = (Map<?, ?>) status.get("routing");
        assertEquals(1L, ((Number) routing.get("lightCalls")).longValue());
        assertEquals(1L, ((Number) routing.get("modelFallbacks")).longValue());
        assertEquals("least-inflight", routing.get("strategy"));

        List<?> models = (List<?>) status.get("models");
        assertEquals(2, models.size(), "状态应同时返回主模型与轻量模型");
        Map<?, ?> lightRow = (Map<?, ?>) models.get(1);
        assertEquals("light", lightRow.get("role"));
        assertEquals("qwen3:1.7b", lightRow.get("model"));
        assertTrue((Boolean) lightRow.get("configured"));
    }

    @Test
    void endpointFailureSwitchesToFallbackProvider() throws Exception {
        String primaryUrl = startServer(false);   // 全部 500
        String backupUrl = startServer(true);     // 全部 200

        LlmProperties properties = properties(primaryUrl);
        properties.setModel("llama3.1:8b");
        properties.setLightFallbackToPrimary(false);
        LlmProperties.Fallback fallback = new LlmProperties.Fallback();
        fallback.setName("backup");
        fallback.setEndpoint(backupUrl);
        fallback.setApiKey("test-key");
        fallback.setModel("llama3.2:3b");
        properties.setFallbacks(List.of(fallback));

        LlmClientService service = new LlmClientService(new ObjectMapper(), properties);
        LlmClientService.ChatResult result = service.chat(messages(), List.of(), 0.1, false);

        assertFalse(result.content().isBlank());
        Map<String, Object> status = service.status();
        List<?> providers = (List<?>) status.get("providers");
        assertEquals(2, providers.size());
        assertTrue(((Number) status.get("failovers")).longValue() >= 1,
                "主端点失败后应记录一次故障切换");
    }

    @Test
    void statusWithoutLightModelKeepsSingleModel() throws Exception {
        String baseUrl = startServer(true);
        LlmProperties properties = properties(baseUrl);
        properties.setModel("llama3.1:8b");
        properties.setLightModel("");

        LlmClientService service = new LlmClientService(new ObjectMapper(), properties);
        Map<String, Object> status = service.status();

        List<?> models = (List<?>) status.get("models");
        assertEquals(1, models.size());
        Map<?, ?> primary = (Map<?, ?>) models.get(0);
        assertEquals("primary", primary.get("role"));
        assertEquals(0L, ((Number) ((Map<?, ?>) status.get("routing")).get("lightCalls")).longValue());
    }

    @Test
    void statusPayloadExposesDualModelContract() throws Exception {
        String baseUrl = startServer(true);
        LlmProperties properties = properties(baseUrl);
        LlmClientService service = new LlmClientService(new ObjectMapper(), properties);

        JsonNode json = new ObjectMapper().valueToTree(Result.ok(service.status()));
        JsonNode data = json.path("data");

        assertEquals(2, data.path("models").size(), "接口应返回主模型与轻量模型两行");
        assertEquals("primary", data.path("models").get(0).path("role").asText());
        assertEquals("light", data.path("models").get(1).path("role").asText());
        assertEquals("least-inflight", data.path("routing").path("strategy").asText());
        assertTrue(data.path("models").get(0).path("available").asBoolean());
        assertTrue(data.path("models").get(0).has("inFlight"), "应返回负载字段");
        assertTrue(data.path("routing").has("modelFallbacks"), "应返回模型回退计数");
        assertTrue(data.path("routing").has("primaryCalls"));
        assertTrue(data.path("routing").has("lightCalls"));
    }

    private LlmProperties properties(String endpoint) {
        LlmProperties properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setEndpoint(endpoint);
        properties.setApiKey("test-key");
        properties.setModel("llama3.1:8b");
        properties.setLightModel("qwen3:1.7b");
        properties.setRouting("least-inflight");
        properties.setTimeoutSeconds(5);
        properties.setMaxTokens(64);
        // 单测不需要真实退避等待：把重试间隔压到 1ms，验证逻辑而非耗时
        properties.getRetry().setBaseDelayMs(1);
        properties.getRetry().setMaxDelayMs(2);
        return properties;
    }

    private List<Map<String, Object>> messages() {
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", "用一句话说明什么是留存率");
        messages.add(user);
        return messages;
    }

    /**
     * @param primaryHealthy true=主模型可用、轻量模型 500；false=全部 500
     */
    private String startServer(boolean primaryHealthy) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean lightRequest = request.contains("qwen3:1.7b");
            boolean ok = primaryHealthy && !lightRequest;
            respond(exchange, ok, lightRequest ? "light-ok" : "primary-ok");
        });
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    private void respond(HttpExchange exchange, boolean ok, String content) throws IOException {
        String body = ok
                ? "{\"choices\":[{\"message\":{\"content\":\"" + content
                        + "\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1}}"
                : "{\"error\":\"upstream failure\"}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(ok ? 200 : 500, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}