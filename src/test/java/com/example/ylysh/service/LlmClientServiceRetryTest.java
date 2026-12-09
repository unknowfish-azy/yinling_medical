package com.example.ylysh.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 大模型瞬断重试（P0）与备用端点切换（P1）验证。
 * <p>
 * 覆盖：正常请求、临时故障重试成功、重试耗尽、客户端错误不重试、
 * 连接被重置重试、主端点不可用切备用、流式首包前重试与流式客户端错误不重试。
 */
class LlmClientServiceRetryTest {

    private final List<AutoCloseable> closeables = new ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable closeable : closeables) {
            closeable.close();
        }
        closeables.clear();
    }

    @Test
    void transientFailureIsRetriedThenSucceeds() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        String baseUrl = startChatServer(List.of(500, 500, 200), requests);

        LlmClientService service = service(properties(baseUrl));

        LlmClientService.ChatResult result = service.chat(messages(), List.of(), 0.1);

        assertEquals("retry-ok", result.content(), "第 3 次尝试成功时应返回正常答复");
        assertEquals(3, requests.get(), "两次 500 后应重试到成功");
        assertEquals(3L, number(service.status().get("attempts")), "每次物理请求都应计入 attempts");
    }

    @Test
    void retryExhaustedThrowsAfterMaxAttempts() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        String baseUrl = startChatServer(List.of(500), requests);

        LlmClientService service = service(properties(baseUrl));

        LlmClientService.LlmException error = assertThrows(LlmClientService.LlmException.class,
                () -> service.chat(messages(), List.of(), 0.1));

        assertTrue(error.getMessage().contains("HTTP 500"), "错误应保留服务商状态码");
        assertEquals(3, requests.get(), "单端点最多尝试 3 次后应失败");
        assertEquals(3L, number(service.status().get("attempts")));
        assertEquals(1L, number(service.status().get("failures")), "重试耗尽后业务层只记一次失败");
    }

    @Test
    void clientErrorIsNotRetried() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        String baseUrl = startChatServer(List.of(401), requests);

        LlmClientService service = service(properties(baseUrl));

        assertThrows(LlmClientService.LlmException.class,
                () -> service.chat(messages(), List.of(), 0.1));

        assertEquals(1, requests.get(), "401 属于配置/权限错误，不应重试");
        assertEquals(1L, number(service.status().get("attempts")));
    }

    @Test
    void connectionResetIsRetried() throws Exception {
        AtomicInteger accepted = new AtomicInteger();
        String baseUrl = startResetServer(accepted);

        LlmClientService service = service(properties(baseUrl));

        LlmClientService.LlmException error = assertThrows(LlmClientService.LlmException.class,
                () -> service.chat(messages(), List.of(), 0.1));

        assertTrue(error.getMessage().contains("大模型调用失败"), "连接被重置应包装为调用失败");
        assertTrue(accepted.get() >= 2, "连接被重置后应重新建立连接重试");
        assertTrue(number(service.status().get("attempts")) >= 2, "重试次数应体现在 attempts 中");
    }

    @Test
    void primaryDownSwitchesToFallbackEndpoint() throws Exception {
        AtomicInteger primaryRequests = new AtomicInteger();
        String primaryUrl = startChatServer(List.of(500), primaryRequests);
        AtomicInteger backupRequests = new AtomicInteger();
        String backupUrl = startChatServer(List.of(200), backupRequests);

        LlmProperties properties = properties(primaryUrl);
        LlmProperties.Fallback backup = new LlmProperties.Fallback();
        backup.setName("backup");
        backup.setEndpoint(backupUrl);
        backup.setApiKey("test-key");
        backup.setModel("backup-model");
        properties.setFallbacks(List.of(backup));

        LlmClientService service = service(properties);
        LlmClientService.ChatResult result = service.chat(messages(), List.of(), 0.1);

        assertEquals("retry-ok", result.content(), "主端点不可用时应由备用端点应答");
        assertEquals(3, primaryRequests.get(), "主端点应按重试上限尝试");
        assertEquals(1, backupRequests.get(), "备用端点一次成功即可");
        assertTrue(number(service.status().get("failovers")) >= 1, "应记录一次故障切换");
        assertEquals(2, ((List<?>) service.status().get("providers")).size());
    }

    @Test
    void consecutiveFailuresCoolPrimaryAndRouteToFallback() throws Exception {
        AtomicInteger primaryRequests = new AtomicInteger();
        String primaryUrl = startChatServer(List.of(500), primaryRequests);
        AtomicInteger backupRequests = new AtomicInteger();
        String backupUrl = startChatServer(List.of(200), backupRequests);

        LlmProperties properties = properties(primaryUrl);
        // 连续失败 1 次即冷却，便于验证「达到阈值后无感切换」
        properties.getCircuit().setFailureThreshold(1);
        properties.getCircuit().setCooldownSeconds(60);
        LlmProperties.Fallback backup = new LlmProperties.Fallback();
        backup.setName("backup");
        backup.setEndpoint(backupUrl);
        backup.setApiKey("test-key");
        backup.setModel("backup-model");
        properties.setFallbacks(List.of(backup));

        LlmClientService service = service(properties);
        service.chat(messages(), List.of(), 0.1);
        service.chat(messages(), List.of(), 0.1);

        assertEquals(3, primaryRequests.get(), "主端点只应在首次调用时尝试，达到阈值后冷却");
        assertEquals(2, backupRequests.get(), "两次问答都应由备用端点承接");
    }

    @Test
    void streamTransientFailureIsRetriedBeforeFirstChunk() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        String baseUrl = startStreamServer(List.of(500, 200), requests);

        LlmClientService service = service(properties(baseUrl));
        List<String> deltas = new ArrayList<>();

        String content = service.streamChat(messages(), 0.1, deltas::add);

        assertEquals("流式-ok", content, "尚未推送片段时应重试并返回完整答复");
        assertEquals("流式-ok", String.join("", deltas), "前端只应收到成功那次的片段");
        assertEquals(2, requests.get(), "流式首包前失败应重试一次");
    }

    @Test
    void streamClientErrorIsNotRetried() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        String baseUrl = startStreamServer(List.of(401), requests);

        LlmClientService service = service(properties(baseUrl));

        assertThrows(LlmClientService.LlmException.class,
                () -> service.streamChat(messages(), 0.1, piece -> { }));
        assertEquals(1, requests.get(), "流式 401 不应重试");
    }

    @Test
    void statusExposesRetryPolicy() {
        LlmClientService service = service(properties("http://127.0.0.1:1/v1"));

        Map<?, ?> retry = (Map<?, ?>) service.status().get("retry");

        assertEquals(3, ((Number) retry.get("maxAttempts")).intValue());
        assertTrue(((Number) retry.get("baseDelayMs")).longValue() >= 0);
        assertFalse(retry.isEmpty());
    }

    private LlmClientService service(LlmProperties properties) {
        return new LlmClientService(new ObjectMapper(), properties);
    }

    private LlmProperties properties(String endpoint) {
        LlmProperties properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setEndpoint(endpoint);
        properties.setApiKey("test-key");
        properties.setModel("test-model");
        properties.setLightModel("");
        properties.setTimeoutSeconds(5);
        properties.setMaxTokens(64);
        // 测试只验证重试与切换逻辑，退避压到毫秒级避免拖慢套件
        properties.getRetry().setMaxAttempts(3);
        properties.getRetry().setBaseDelayMs(1);
        properties.getRetry().setMaxDelayMs(2);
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

    private long number(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    /**
     * 按序列返回状态码的对话端点；序列用尽后重复最后一个状态码。
     */
    private String startChatServer(List<Integer> statuses, AtomicInteger requests) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            int index = requests.getAndIncrement();
            int status = statuses.get(Math.min(index, statuses.size() - 1));
            exchange.getRequestBody().readAllBytes();
            String body = status == 200
                    ? "{\"choices\":[{\"message\":{\"content\":\"retry-ok\"},\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1}}"
                    : "{\"error\":\"upstream " + status + "\"}";
            respondJson(exchange, status, body);
        });
        server.start();
        closeables.add(() -> server.stop(0));
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    /**
     * 按序列返回状态码的流式端点；200 时推送两段 delta 与结束标记。
     */
    private String startStreamServer(List<Integer> statuses, AtomicInteger requests) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            int index = requests.getAndIncrement();
            int status = statuses.get(Math.min(index, statuses.size() - 1));
            exchange.getRequestBody().readAllBytes();
            if (status != 200) {
                respondJson(exchange, status, "{\"error\":\"upstream " + status + "\"}");
                return;
            }
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            String payload = "data: {\"choices\":[{\"delta\":{\"content\":\"流式\"}}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"content\":\"-ok\"}}]}\n\n"
                    + "data: [DONE]\n\n";
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        });
        server.start();
        closeables.add(() -> server.stop(0));
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    /**
     * 只接受连接并立即 RST 关闭，用于模拟生产上遇到的 Connection reset。
     */
    private String startResetServer(AtomicInteger accepted) throws IOException {
        ServerSocket serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread thread = new Thread(() -> {
            while (!serverSocket.isClosed()) {
                try (Socket client = serverSocket.accept()) {
                    accepted.incrementAndGet();
                    client.setSoLinger(true, 0);
                } catch (IOException e) {
                    return;
                }
            }
        }, "llm-reset-server");
        thread.setDaemon(true);
        thread.start();
        closeables.add(serverSocket);
        return "http://127.0.0.1:" + serverSocket.getLocalPort() + "/v1";
    }

    private void respondJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}