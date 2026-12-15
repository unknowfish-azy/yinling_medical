package com.example.ylysh.service;

import com.example.ylysh.agent.McpProtocol;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 调用华为云 AgentArts 平台上已发布智能体的客户端。
 * <p>
 * 与运行时端点（本服务被平台调用）方向相反：这里由本服务主动调用平台上的智能体，
 * 用于「平台编排 + 本地业务系统」混合场景，例如把社区处置策略交给平台侧 Agent 生成。
 * <p>
 * 对齐官方 runAgent 接口：
 * {@code POST /v1/{project_id}/agents/{agent_id}/conversations/{conversation_id}}，
 * 请求头 {@code X-Auth-Token}（IAM Token），请求体 {@code {"query": ...}}，
 * 响应为 SSE，逐条 {@code data:{"event":"message","content":"..."}} 增量拼接。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentArtsClientService {

    private static final String EVENT_MESSAGE = "message";

    private final ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Value("${agentarts.client.enabled:false}")
    private boolean enabled;

    /** 平台接入地址，例如 https://agentarts.cn-north-4.myhuaweicloud.com */
    @Value("${agentarts.client.endpoint:}")
    private String endpoint;

    @Value("${agentarts.client.project-id:}")
    private String projectId;

    @Value("${agentarts.client.agent-id:}")
    private String agentId;

    /** IAM 用户 Token（X-Auth-Token）；与 api-key 二选一 */
    @Value("${agentarts.client.auth-token:}")
    private String authToken;

    /** 平台 API Key；配置后以 Authorization: Bearer 发送 */
    @Value("${agentarts.client.api-key:}")
    private String apiKey;

    /** 运行模式：published 发布版 / debug 调试版 */
    @Value("${agentarts.client.invoke-mode:published}")
    private String invokeMode;

    @Value("${agentarts.client.timeout-seconds:60}")
    private int timeoutSeconds;

    /** 一次调用的结果：成功内容、HTTP 状态与失败原因 */
    public record InvocationResult(boolean success, String content, int status, String error) {
    }

    public boolean isConfigured() {
        return enabled
                && !blank(endpoint) && !blank(projectId) && !blank(agentId)
                && (!blank(authToken) || !blank(apiKey));
    }

    /** 配置状态：管理端与赛题材料直接引用，不暴露密钥本身 */
    public Map<String, Object> status() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("enabled", enabled);
        body.put("configured", isConfigured());
        body.put("endpoint", blank(endpoint) ? "" : endpoint);
        body.put("projectId", blank(projectId) ? "" : projectId);
        body.put("agentId", blank(agentId) ? "" : agentId);
        body.put("invokeMode", blank(invokeMode) ? "published" : invokeMode);
        body.put("auth", !blank(authToken) ? "iam-token" : (blank(apiKey) ? "none" : "api-key"));
        body.put("api", "POST /v1/{project_id}/agents/{agent_id}/conversations/{conversation_id}");
        return body;
    }

    /**
     * 调用平台智能体。
     *
     * @param query          用户问题
     * @param conversationId 会话ID；为空时自动生成，平台侧按该ID维护上下文
     */
    public InvocationResult invoke(String query, String conversationId) {
        if (!isConfigured()) {
            return new InvocationResult(false, "", 0, "AgentArts 客户端未配置：请设置 agentarts.client.* 或 AGENTARTS_* 环境变量");
        }
        if (blank(query)) {
            return new InvocationResult(false, "", 0, "问题不能为空");
        }
        String conversation = blank(conversationId) ? "ylysh-" + System.currentTimeMillis() : conversationId.trim();
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("query", query);
            payload.put("stream", true);
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(conversation)))
                    .timeout(Duration.ofSeconds(Math.max(5, timeoutSeconds)))
                    .header("Content-Type", "application/json")
                    .header("X-Invoke-Mode", blank(invokeMode) ? "published" : invokeMode)
                    .header("stream", "true")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(payload), StandardCharsets.UTF_8));
            if (!blank(authToken)) {
                builder.header("X-Auth-Token", authToken.trim());
            } else {
                builder.header("Authorization", "Bearer " + apiKey.trim());
            }

            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2) {
                String error = "平台返回 " + response.statusCode() + "：" + abbreviate(response.body());
                log.warn("调用 AgentArts 失败，agentId={}，{}", agentId, error);
                return new InvocationResult(false, "", response.statusCode(), error);
            }
            String content = parse(response.body());
            if (blank(content)) {
                return new InvocationResult(false, "", response.statusCode(), "平台返回内容为空");
            }
            return new InvocationResult(true, content, response.statusCode(), "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new InvocationResult(false, "", 0, "调用被中断");
        } catch (Exception e) {
            log.warn("调用 AgentArts 异常，agentId={}，原因：{}", agentId, e.getMessage());
            return new InvocationResult(false, "", 0, "调用异常：" + e.getMessage());
        }
    }

    private String url(String conversationId) {
        String base = endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
        return base + "/v1/" + projectId.trim() + "/agents/" + agentId.trim()
                + "/conversations/" + conversationId;
    }

    /**
     * 解析平台响应：优先按 SSE 逐条取 {@code event=message} 的 content 拼接；
     * 若平台直接返回 JSON，则取常见字段，保证两种返回形状都能用。
     */
    String parse(String body) {
        if (blank(body)) {
            return "";
        }
        String trimmed = body.trim();
        if (!trimmed.startsWith("data:") && !trimmed.contains("\ndata:")) {
            return parseJson(trimmed);
        }
        StringBuilder content = new StringBuilder();
        for (String line : trimmed.split("\\r?\\n")) {
            String value = line.trim();
            if (!value.startsWith("data:")) {
                continue;
            }
            String data = value.substring("data:".length()).trim();
            if (data.isEmpty() || "[DONE]".equals(data)) {
                continue;
            }
            try {
                JsonNode node = objectMapper.readTree(data);
                String event = node.path("event").asText("");
                if (EVENT_MESSAGE.equals(event) || event.isEmpty()) {
                    String piece = node.path("content").asText("");
                    if (piece.isEmpty()) {
                        piece = node.path("answer").asText("");
                    }
                    content.append(piece);
                }
            } catch (Exception e) {
                // 单条增量解析失败不能让整次调用失败，跳过并继续拼接后续片段
                log.debug("忽略无法解析的 SSE 片段：{}", abbreviate(data));
            }
        }
        return content.toString();
    }

    private String parseJson(String body) {
        try {
            JsonNode node = objectMapper.readTree(body);
            for (String key : new String[]{"content", "answer", "response", "output", "reply"}) {
                String value = node.path(key).asText("");
                if (!value.isEmpty()) {
                    return value;
                }
            }
            if (node.has("data")) {
                return node.path("data").asText("");
            }
        } catch (Exception e) {
            log.debug("AgentArts 响应不是 JSON：{}", abbreviate(body));
        }
        return "";
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String abbreviate(String value) {
        if (value == null) {
            return "";
        }
        String single = value.replaceAll("\\s+", " ").trim();
        return single.length() <= 200 ? single : single.substring(0, 200) + "...";
    }

    /** 供 /api/agent/agentarts/status 展示的协议提示，与 MCP 服务名保持同源 */
    public String agentName() {
        return McpProtocol.SERVER_NAME;
    }
}
