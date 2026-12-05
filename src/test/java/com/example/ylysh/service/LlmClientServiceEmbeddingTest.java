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
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 向量化分片回归：DashScope text-embedding-v3 单次最多 10 条，
 * 知识库一次性提交上百条会被拒，导致向量索引为空、语义检索静默降级。
 */
class LlmClientServiceEmbeddingTest {

    private final List<HttpServer> servers = new ArrayList<>();

    @AfterEach
    void stopServers() {
        servers.forEach(server -> server.stop(0));
        servers.clear();
    }

    @Test
    void splitsLargeInputIntoLegalBatches() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        String baseUrl = startEmbeddingServer(requests);
        LlmClientService service = service(baseUrl);

        List<String> texts = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            texts.add("知识条目 " + i);
        }

        List<List<Double>> vectors = service.embed(texts);

        assertEquals(25, vectors.size(), "分片后应返回与输入等量的向量");
        assertEquals(3, requests.get(), "25 条应拆成 10+10+5 三次请求");
    }

    @Test
    void singleSmallBatchStaysOneRequest() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        String baseUrl = startEmbeddingServer(requests);
        LlmClientService service = service(baseUrl);

        List<List<Double>> vectors = service.embed(List.of("一条知识"));

        assertEquals(1, vectors.size());
        assertEquals(1, requests.get());
        assertTrue(vectors.get(0).size() >= 2);
    }

    @Test
    void rejectsOversizedBatchFromServerAndFallsBack() throws Exception {
        // 模拟服务端真实限制：超过 10 条返回 400
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            JsonNode body = new ObjectMapper().readTree(exchange.getRequestBody().readAllBytes());
            int size = body.path("input").size();
            if (size > 10) {
                respond(exchange, 400, "{\"error\":{\"message\":\"batch size is invalid\"}}");
            } else {
                requireOk(exchange, size);
            }
        });
        server.start();
        servers.add(server);
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";

        LlmClientService service = service(baseUrl);
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            texts.add("条目 " + i);
        }

        assertEquals(12, service.embed(texts).size(), "分片后不应再触发 batch size 限制");
    }

    private LlmClientService service(String baseUrl) {
        LlmProperties properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setEndpoint(baseUrl);
        properties.setApiKey("test-key");
        properties.setModel("qwen-plus");
        properties.setLightModel("");
        properties.setEmbeddingModel("text-embedding-v3");
        properties.setTimeoutSeconds(5);
        return new LlmClientService(new ObjectMapper(), properties);
    }

    /** 与 DashScope 一致：超过 10 条返回 400，否则返回等量二维向量 */
    private String startEmbeddingServer(AtomicInteger requests) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            requests.incrementAndGet();
            JsonNode body = new ObjectMapper().readTree(exchange.getRequestBody().readAllBytes());
            int size = body.path("input").size();
            if (size > 10) {
                respond(exchange, 400,
                        "{\"error\":{\"message\":\"Value error, batch size is invalid, it should not be larger than 10\"}}");
            } else {
                requireOk(exchange, size);
            }
        });
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    private void requireOk(HttpExchange exchange, int size) throws IOException {
        StringBuilder data = new StringBuilder();
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                data.append(',');
            }
            data.append("{\"embedding\":[0.1,0.2,0.3]}");
        }
        respond(exchange, 200, "{\"data\":[" + data + "]}");
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}