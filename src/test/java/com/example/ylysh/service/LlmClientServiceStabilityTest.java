package com.example.ylysh.service;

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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 输出稳定性：采样参数下发、空响应换源、纯工具调用不被误判。
 * <p>
 * 空正文被当成成功返回时，上层会拼出空白答复，用户侧表现就是「点了没反应」；
 * 这几个用例把该行为钉住，避免回归。
 */
class LlmClientServiceStabilityTest {

    private final List<HttpServer> servers = new ArrayList<>();
    private final List<String> requestBodies = new ArrayList<>();

    @AfterEach
    void stopServers() {
        servers.forEach(server -> server.stop(0));
        servers.clear();
        requestBodies.clear();
    }

    @Test
    void samplingParametersAreSentOnlyWhenConfigured() throws Exception {
        String baseUrl = startServer("{\"choices\":[{\"message\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}");
        LlmProperties properties = properties(baseUrl);
        properties.setTopP(0.9);
        properties.setRepetitionPenalty(1.15);
        properties.setPresencePenalty(0);

        new LlmClientService(new ObjectMapper(), properties).chat(messages(), List.of(), 0.2);

        JsonNode body = new ObjectMapper().readTree(requestBodies.get(0));
        assertEquals(0.9, body.path("top_p").asDouble(), 1e-9, "应下发 top_p");
        assertEquals(1.15, body.path("repetition_penalty").asDouble(), 1e-9, "应下发 repetition_penalty");
        assertFalse(body.has("presence_penalty"), "未配置的惩罚项不应出现在请求体里");
    }

    @Test
    void unconfiguredSamplingKeepsRequestBodyUnchanged() throws Exception {
        String baseUrl = startServer("{\"choices\":[{\"message\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}");
        LlmProperties properties = properties(baseUrl);

        new LlmClientService(new ObjectMapper(), properties).chat(messages(), List.of(), 0.2);

        JsonNode body = new ObjectMapper().readTree(requestBodies.get(0));
        assertFalse(body.has("top_p"), "未配置时不下发，避免网关不识别导致 400");
        assertFalse(body.has("repetition_penalty"));
    }

    @Test
    void emptyContentFailsOverToNextEndpoint() throws Exception {
        String blankUrl = startServer("{\"choices\":[{\"message\":{\"content\":\" \"},\"finish_reason\":\"stop\"}]}");
        String backupUrl = startServer("{\"choices\":[{\"message\":{\"content\":\"备用端点答复\"},\"finish_reason\":\"stop\"}]}");

        LlmProperties properties = properties(blankUrl);
        properties.setLightFallbackToPrimary(false);
        LlmProperties.Fallback fallback = new LlmProperties.Fallback();
        fallback.setName("backup");
        fallback.setEndpoint(backupUrl);
        fallback.setApiKey("test-key");
        fallback.setModel("backup-model");
        properties.setFallbacks(List.of(fallback));

        LlmClientService.ChatResult result =
                new LlmClientService(new ObjectMapper(), properties).chat(messages(), List.of(), 0.2);

        assertEquals("备用端点答复", result.content(), "空正文应视为失败并切换到备用端点");
    }

    @Test
    void emptyContentWithoutFallbackThrowsInsteadOfReturningBlank() throws Exception {
        String blankUrl = startServer("{\"choices\":[{\"message\":{\"content\":\"\"},\"finish_reason\":\"stop\"}]}");
        LlmProperties properties = properties(blankUrl);

        LlmClientService service = new LlmClientService(new ObjectMapper(), properties);
        assertThrows(LlmClientService.LlmException.class,
                () -> service.chat(messages(), List.of(), 0.2),
                "没有任何可用内容时应抛错，由上层降级而不是返回空串");
    }

    @Test
    void toolCallOnlyResponseIsNotTreatedAsEmpty() throws Exception {
        String baseUrl = startServer("{\"choices\":[{\"message\":{\"content\":null,\"tool_calls\":["
                + "{\"id\":\"c1\",\"type\":\"function\",\"function\":{\"name\":\"queryElder\","
                + "\"arguments\":\"{}\"}}]},\"finish_reason\":\"tool_calls\"}]}");
        LlmProperties properties = properties(baseUrl);

        LlmClientService.ChatResult result = new LlmClientService(new ObjectMapper(), properties)
                .chat(messages(), List.of(toolDefinition()), 0.0);

        assertTrue(result.content().isBlank());
        assertEquals(1, result.toolCalls().size(), "纯工具调用是合法响应，不能被当成空响应重试");
        assertEquals("queryElder", result.toolCalls().get(0).name());
    }

    private Map<String, Object> toolDefinition() {
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", "queryElder");
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("type", "function");
        tool.put("function", function);
        return tool;
    }

    private LlmProperties properties(String endpoint) {
        LlmProperties properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setEndpoint(endpoint);
        properties.setApiKey("test-key");
        properties.setModel("llama3.1:8b");
        properties.setLightModel("");
        properties.setTimeoutSeconds(5);
        properties.setMaxTokens(64);
        properties.getRetry().setBaseDelayMs(1);
        properties.getRetry().setMaxDelayMs(2);
        return properties;
    }

    private List<Map<String, Object>> messages() {
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", "今天吃药了吗");
        messages.add(user);
        return messages;
    }

    private String startServer(String responseBody) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, responseBody);
        });
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    private void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}