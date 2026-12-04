package com.example.ylysh.service;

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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 推理模型通道：reasoning_effort 发送时机与 reasoning_content 解析。 */
class LlmClientServiceReasoningTest {

    private final List<HttpServer> servers = new ArrayList<>();

    @AfterEach
    void stopServers() {
        servers.forEach(server -> server.stop(0));
        servers.clear();
    }

    @Test
    void sendsReasoningEffortAndParsesReasoningContent() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        String baseUrl = startServer(requestBody);

        LlmProperties properties = properties(baseUrl);
        properties.setReasoningEffort("high");
        LlmClientService service = new LlmClientService(new ObjectMapper(), properties);

        LlmClientService.ChatResult result = service.chat(messages(), List.of(), 0.1);

        assertEquals("ok", result.content());
        assertEquals("先核对证据再回答", result.reasoning(), "应解析 reasoning_content 且不混入正文");
        assertTrue(requestBody.get().contains("\"reasoning_effort\":\"high\""),
                "配置推理强度后请求体应带 reasoning_effort");
    }

    @Test
    void omitsReasoningEffortWhenNotConfigured() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        String baseUrl = startServer(requestBody);

        LlmProperties properties = properties(baseUrl);
        properties.setReasoningEffort("");
        LlmClientService service = new LlmClientService(new ObjectMapper(), properties);

        service.chat(messages(), List.of(), 0.1);

        assertFalse(requestBody.get().contains("reasoning_effort"),
                "未配置时不得发送 reasoning_effort，避免普通对话模型 400");
    }

    @Test
    void statusExposesReasoningEffort() throws Exception {
        LlmProperties properties = properties(startServer(new AtomicReference<>()));
        properties.setReasoningEffort("medium");
        LlmClientService service = new LlmClientService(new ObjectMapper(), properties);

        assertEquals("medium", service.status().get("reasoningEffort"));
    }

    private LlmProperties properties(String endpoint) {
        LlmProperties properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setEndpoint(endpoint);
        properties.setApiKey("test-key");
        properties.setModel("deepseek-reasoner");
        properties.setTimeoutSeconds(5);
        properties.setMaxTokens(64);
        return properties;
    }

    private List<Map<String, Object>> messages() {
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", "她今天吃药了吗");
        messages.add(user);
        return messages;
    }

    private String startServer(AtomicReference<String> requestBody) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange);
        });
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    private void respond(HttpExchange exchange) throws IOException {
        String body = "{\"choices\":[{\"message\":{\"content\":\"ok\","
                + "\"reasoning_content\":\"先核对证据再回答\"},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":2}}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}