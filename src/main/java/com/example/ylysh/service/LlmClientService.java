package com.example.ylysh.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 华为云 ModelArts Studio 大模型客户端（OpenAI 兼容协议）。
 * <p>
 * 支持 MaaS 提供的盘古 / DeepSeek 等模型，也兼容任何 OpenAI 兼容网关。
 * 统一封装超时、鉴权、Function Calling 解析与调用统计，供照护智能体使用；
 * 未配置或调用失败时由上层自动降级为本地规则引擎，保证演示不中断。
 */
@Slf4j
@Service
public class LlmClientService {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final boolean enabled;
    private final String endpoint;
    private final String apiKey;
    private final String model;
    private final String provider;
    private final int timeoutSeconds;
    private final int maxTokens;

    private final AtomicLong calls = new AtomicLong();
    private final AtomicLong successes = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong totalLatency = new AtomicLong();
    private volatile String lastError;
    private volatile String lastCallAt;

    public LlmClientService(ObjectMapper objectMapper,
                            @Value("${agent.llm.enabled:false}") boolean enabled,
                            @Value("${agent.llm.endpoint:}") String endpoint,
                            @Value("${agent.llm.api-key:}") String apiKey,
                            @Value("${agent.llm.model:}") String model,
                            @Value("${agent.llm.provider:auto}") String provider,
                            @Value("${agent.llm.timeout-seconds:20}") int timeoutSeconds,
                            @Value("${agent.llm.max-tokens:500}") int maxTokens) {
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.endpoint = endpoint == null ? "" : endpoint.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model == null ? "" : model.trim();
        this.provider = provider == null ? "auto" : provider.trim();
        this.timeoutSeconds = timeoutSeconds;
        this.maxTokens = maxTokens;
    }

    public boolean isAvailable() {
        return enabled && !endpoint.isBlank() && !model.isBlank();
    }

    public String modelName() {
        return model;
    }

    public String providerLabel() {
        String configured = provider == null ? "" : provider.toLowerCase();
        if (configured.contains("modelarts")) {
            return "华为云 ModelArts Studio";
        }
        if (configured.contains("pangu") || configured.contains("盘古")) {
            return "华为云盘古大模型";
        }
        if (configured.contains("openai")) {
            return "OpenAI 兼容接口";
        }
        String lower = endpoint.toLowerCase();
        if (lower.contains("modelarts")) {
            return "华为云 ModelArts Studio";
        }
        if (lower.contains("huaweicloud") || lower.contains("myhuaweicloud")) {
            return "华为云大模型服务";
        }
        return "OpenAI 兼容大模型";
    }

    /**
     * 发起一次对话补全。
     *
     * @param messages 消息列表（role/content）
     * @param tools    Function Calling 工具定义，可为空
     * @param temperature 采样温度
     */
    public ChatResult chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                           double temperature) {
        if (!isAvailable()) {
            throw new LlmException("大模型未启用或配置不完整");
        }
        long start = System.currentTimeMillis();
        calls.incrementAndGet();
        lastCallAt = LocalDateTime.now().format(TIME_FORMATTER);
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("messages", messages);
            body.put("temperature", temperature);
            body.put("max_tokens", maxTokens);
            body.put("stream", false);
            if (tools != null && !tools.isEmpty()) {
                body.put("tools", tools);
                body.put("tool_choice", "auto");
            }

            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(chatUrl()))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
            if (!apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey);
            }

            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2) {
                throw new LlmException("大模型接口返回 HTTP " + response.statusCode()
                        + "：" + abbreviate(response.body(), 160));
            }

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode message = root.path("choices").path(0).path("message");
            String content = message.path("content").asText("");
            List<ToolCall> toolCalls = parseToolCalls(message.path("tool_calls"));
            JsonNode usage = root.path("usage");

            long latency = System.currentTimeMillis() - start;
            totalLatency.addAndGet(latency);
            successes.incrementAndGet();
            lastError = null;
            return new ChatResult(content == null ? "" : content.trim(), toolCalls,
                    usage.path("prompt_tokens").asInt(0), usage.path("completion_tokens").asInt(0),
                    latency, root.path("choices").path(0).path("finish_reason").asText(""));
        } catch (Exception e) {
            failures.incrementAndGet();
            lastError = e.getMessage();
            if (e instanceof LlmException llmException) {
                throw llmException;
            }
            throw new LlmException("大模型调用失败：" + e.getMessage(), e);
        }
    }

    /**
     * 接入检测：发送一次最小请求，返回耗时与模型真实回复片段。
     */
    public Map<String, Object> test() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", enabled);
        result.put("configured", isAvailable());
        result.put("provider", providerLabel());
        result.put("model", model);
        result.put("endpoint", endpoint);
        if (!isAvailable()) {
            result.put("ok", false);
            result.put("message", !enabled
                    ? "大模型未启用：设置 AGENT_LLM_ENABLED=true 并配置 ModelArts Studio 地址与模型名"
                    : "配置不完整：请检查 AGENT_LLM_ENDPOINT、AGENT_LLM_MODEL");
            result.put("missing", missingConfig());
            return result;
        }
        try {
            List<Map<String, Object>> messages = new ArrayList<>();
            Map<String, Object> system = new LinkedHashMap<>();
            system.put("role", "system");
            system.put("content", "你是华为云大模型接入检测助手，请用一句不超过 30 字的话确认服务可用。");
            messages.add(system);
            Map<String, Object> user = new LinkedHashMap<>();
            user.put("role", "user");
            user.put("content", "请回复：连接正常，可以开始照护问答。");
            messages.add(user);

            ChatResult chat = chat(messages, List.of(), 0.1);
            result.put("ok", true);
            result.put("latencyMs", chat.latencyMs());
            result.put("sample", abbreviate(chat.content(), 120));
            result.put("promptTokens", chat.promptTokens());
            result.put("completionTokens", chat.completionTokens());
            result.put("message", "接入成功：" + providerLabel() + " · " + model
                    + " · " + chat.latencyMs() + "ms");
        } catch (Exception e) {
            result.put("ok", false);
            result.put("message", e.getMessage());
            result.put("missing", missingConfig());
        }
        result.putAll(stats());
        return result;
    }

    /**
     * 调用状态与统计，供前端展示大模型可观测性。
     */
    public Map<String, Object> status() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", enabled);
        data.put("configured", isAvailable());
        data.put("provider", providerLabel());
        data.put("model", model);
        data.put("endpoint", endpoint);
        data.put("timeoutSeconds", timeoutSeconds);
        data.put("maxTokens", maxTokens);
        data.put("missing", missingConfig());
        data.putAll(stats());
        return data;
    }

    private Map<String, Object> stats() {
        long totalCalls = calls.get();
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("calls", totalCalls);
        stats.put("successes", successes.get());
        stats.put("failures", failures.get());
        stats.put("avgLatencyMs", totalCalls == 0 ? 0 : totalLatency.get() / totalCalls);
        stats.put("lastCallAt", lastCallAt);
        stats.put("lastError", lastError);
        return stats;
    }

    private List<String> missingConfig() {
        List<String> missing = new ArrayList<>();
        if (!enabled) {
            missing.add("AGENT_LLM_ENABLED=true");
        }
        if (endpoint.isBlank()) {
            missing.add("AGENT_LLM_ENDPOINT（如 https://api.modelarts-maas.com/v1）");
        }
        if (model.isBlank()) {
            missing.add("AGENT_LLM_MODEL（如 pangu-chat 或 deepseek-v3）");
        }
        if (apiKey.isBlank()) {
            missing.add("AGENT_LLM_API_KEY（ModelArts Studio API Key）");
        }
        return missing;
    }

    private List<ToolCall> parseToolCalls(JsonNode node) {
        List<ToolCall> calls = new ArrayList<>();
        if (!node.isArray()) {
            return calls;
        }
        for (JsonNode item : node) {
            String id = item.path("id").asText("");
            String name = item.path("function").path("name").asText("");
            String arguments = item.path("function").path("arguments").asText("{}");
            if (!name.isBlank()) {
                calls.add(new ToolCall(id, name, arguments));
            }
        }
        return calls;
    }

    private String chatUrl() {
        String url = endpoint.replaceAll("/+$", "");
        if (url.endsWith("/chat/completions")) {
            return url;
        }
        return url + "/chat/completions";
    }

    private String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    /** 单次对话结果 */
    public record ChatResult(String content, List<ToolCall> toolCalls, int promptTokens,
                             int completionTokens, long latencyMs, String finishReason) {
    }

    /** 模型返回的工具调用 */
    public record ToolCall(String id, String name, String arguments) {
    }

    /** 大模型调用异常 */
    public static class LlmException extends RuntimeException {
        public LlmException(String message) {
            super(message);
        }

        public LlmException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
