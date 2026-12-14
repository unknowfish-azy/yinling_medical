package com.example.ylysh.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 华为云 ModelArts Studio 大模型客户端（OpenAI 兼容协议）。
 * <p>
 * 支持 MaaS 提供的盘古 / DeepSeek 等模型，也兼容任何 OpenAI 兼容网关。
 * 统一封装超时、鉴权、Function Calling 解析与调用统计，供照护智能体使用；
 * 未配置或调用失败时由上层自动降级为本地规则引擎，保证演示不中断。
 * <p>
 * 多端点：主端点失败会按 {@code agent.llm.fallbacks} 的顺序换备用源继续，
 * 连续失败的端点进入冷却（见 {@link LlmProviderChain}）。流式回答一旦已经推给前端，
 * 就不再做切换——否则用户会看到两段拼接的回答。
 */
@Slf4j
@Service
public class LlmClientService {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** DashScope text-embedding-v3 单次最多 10 条，超出会被服务端以 batch size invalid 拒绝 */
    private static final int EMBED_BATCH_SIZE = 10;

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final boolean enabled;
    private final String provider;
    private final String lightModel;
    private final String routing;
    private final boolean lightFallbackToPrimary;
    private final String reasoningEffort;
    private final LlmProviderChain chain;
    /** 传输层瞬断重试参数（P0），见 {@link LlmProperties.Retry} */
    private final LlmProperties.Retry retry;
    /** 输入单价：每百万 token 费用，用于生成用量成本归集；0 表示不计价 */
    private final double costPerMillionInput;
    /** 输出单价：每百万 token 费用，口径同 {@link #costPerMillionInput} */
    private final double costPerMillionOutput;
    /** 采样参数：0 表示请求体不带该字段，见 {@link LlmProperties} */
    private final double topP;
    private final double repetitionPenalty;
    private final double presencePenalty;

    // 口径说明：calls 是一次业务调用，attempts 是实际发出的请求数（含换源重试）
    private final AtomicLong calls = new AtomicLong();
    private final AtomicLong attempts = new AtomicLong();
    private final AtomicLong successes = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong primaryCalls = new AtomicLong();
    private final AtomicLong lightCalls = new AtomicLong();
    private final AtomicLong modelFallbacks = new AtomicLong();

    /** 「端点|模型」维度的在途请求数，用于 least-inflight 路由与状态展示 */
    private final Map<String, AtomicInteger> inFlight = new ConcurrentHashMap<>();
    private final AtomicLong totalLatency = new AtomicLong();
    private volatile String lastError;
    private volatile String lastCallAt;

    public LlmClientService(ObjectMapper objectMapper, LlmProperties properties) {
        this.objectMapper = objectMapper;
        this.enabled = properties.isEnabled();
        this.provider = properties.getProvider() == null ? "auto" : properties.getProvider().trim();
        this.lightModel = trim(properties.getLightModel());
        this.routing = properties.getRouting() == null ? "priority" : properties.getRouting().trim();
        this.lightFallbackToPrimary = properties.isLightFallbackToPrimary();
        this.reasoningEffort = trim(properties.getReasoningEffort());
        this.chain = new LlmProviderChain(buildEndpoints(properties),
                properties.getCircuit().getFailureThreshold(),
                properties.getCircuit().getCooldownSeconds());
        this.retry = properties.getRetry() == null ? new LlmProperties.Retry() : properties.getRetry();
        this.costPerMillionInput = properties.getCostPerMillionInput();
        this.costPerMillionOutput = properties.getCostPerMillionOutput();
        this.topP = properties.getTopP();
        this.repetitionPenalty = properties.getRepetitionPenalty();
        this.presencePenalty = properties.getPresencePenalty();
    }

    private List<LlmProviderChain.Endpoint> buildEndpoints(LlmProperties properties) {
        List<LlmProviderChain.Endpoint> endpoints = new ArrayList<>();
        endpoints.add(new LlmProviderChain.Endpoint(
                blankToDefault(properties.getProvider(), "primary"),
                trim(properties.getEndpoint()), trim(properties.getApiKey()), trim(properties.getModel()),
                properties.getTimeoutSeconds(), properties.getMaxTokens(),
                trim(properties.getEmbeddingModel())));
        if (properties.getFallbacks() != null) {
            for (LlmProperties.Fallback fallback : properties.getFallbacks()) {
                if (fallback == null) {
                    continue;
                }
                endpoints.add(new LlmProviderChain.Endpoint(
                        blankToDefault(fallback.getName(), trim(fallback.getModel())),
                        trim(fallback.getEndpoint()), trim(fallback.getApiKey()), trim(fallback.getModel()),
                        fallback.getTimeoutSeconds() == null
                                ? properties.getTimeoutSeconds() : fallback.getTimeoutSeconds(),
                        fallback.getMaxTokens() == null
                                ? properties.getMaxTokens() : fallback.getMaxTokens(),
                        fallback.getEmbeddingModel() == null
                                ? trim(properties.getEmbeddingModel()) : trim(fallback.getEmbeddingModel())));
            }
        }
        return endpoints;
    }

    /** 是否支持向量化（用于知识库语义检索），未配置 embedding-model 时自动关闭 */
    public boolean embeddingAvailable() {
        return isAvailable() && chain.all().stream().anyMatch(LlmProviderChain.Endpoint::supportsEmbedding);
    }

    /**
     * 文本向量化（OpenAI 兼容 /embeddings）。
     * 失败时返回空列表，由调用方降级为关键词检索。
     */
    public List<List<Double>> embed(List<String> texts) {
        if (!embeddingAvailable() || texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<LlmProviderChain.Endpoint> candidates = new ArrayList<>();
        chain.candidates().stream().filter(LlmProviderChain.Endpoint::supportsEmbedding).forEach(candidates::add);
        if (candidates.isEmpty()) {
            chain.all().stream().filter(LlmProviderChain.Endpoint::supportsEmbedding).forEach(candidates::add);
        }
        for (LlmProviderChain.Endpoint endpoint : candidates) {
            try {
                List<List<Double>> vectors = new ArrayList<>();
                for (int from = 0; from < texts.size(); from += EMBED_BATCH_SIZE) {
                    int to = Math.min(from + EMBED_BATCH_SIZE, texts.size());
                    vectors.addAll(doEmbed(endpoint, texts.subList(from, to)));
                }
                chain.recordSuccess(endpoint);
                return vectors;
            } catch (Exception e) {
                chain.recordFailure(endpoint, e.getMessage());
                log.warn("向量化失败（{}），尝试下一个端点：{}", endpoint.label(), e.getMessage());
            }
        }
        log.warn("全部向量化端点不可用，知识库降级为关键词检索");
        return List.of();
    }

    private List<List<Double>> doEmbed(LlmProviderChain.Endpoint endpoint, List<String> texts) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", endpoint.embeddingModel());
        body.put("input", texts);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint.embeddingUrl()))
                .timeout(Duration.ofSeconds(endpoint.timeoutSeconds()))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
        if (!endpoint.apiKey().isBlank()) {
            builder.header("Authorization", "Bearer " + endpoint.apiKey());
        }
        // 向量化同样受外部网关抖动影响，先按重试策略兜一次再交给上层降级
        HttpResponse<String> response = withRetry("向量化", () -> {
            HttpResponse<String> resp = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() / 100 != 2) {
                throw new LlmException("向量化接口返回 HTTP " + resp.statusCode()
                        + "：" + abbreviate(resp.body(), 120), null, isRetryableStatus(resp.statusCode()));
            }
            return resp;
        });
        JsonNode data = objectMapper.readTree(response.body()).path("data");
        List<List<Double>> vectors = new ArrayList<>();
        for (JsonNode item : data) {
            List<Double> vector = new ArrayList<>();
            for (JsonNode value : item.path("embedding")) {
                vector.add(value.asDouble());
            }
            vectors.add(vector);
        }
        return vectors;
    }

    public boolean isAvailable() {
        return enabled && !chain.isEmpty();
    }

    public String modelName() {
        LlmProviderChain.Endpoint primary = chain.primary();
        return primary == null ? "" : primary.model();
    }

    /** 轻量模型名：未配置时回退主模型，调用方不需要判断空值 */
    /** 嵌入模型名：用于标记向量库里的向量是哪一个模型生成的，换模型后必须重建索引 */
    public String embeddingModelName() {
        LlmProviderChain.Endpoint primary = chain.primary();
        if (primary == null) {
            return "";
        }
        String embedding = primary.embeddingModel();
        return embedding == null || embedding.isBlank() ? primary.model() : embedding;
    }

    public String lightModelName() {
        return lightModel.isBlank() ? modelName() : lightModel;
    }

    /** 本次调用使用的模型：只有主端点切轻模型，备用端点保持各自配置 */
    private String modelOf(LlmProviderChain.Endpoint endpoint, boolean light) {
        if (!light || lightModel.isBlank()) {
            return endpoint.model();
        }
        return endpoint.equals(chain.primary()) ? lightModel : endpoint.model();
    }

    public String providerLabel() {
        LlmProviderChain.Endpoint primary = chain.primary();
        String base = primary == null ? "未配置大模型" : labelOf(provider, primary.endpoint());
        int fallbacks = Math.max(0, chain.all().size() - 1);
        return fallbacks == 0 ? base : base + "（+" + fallbacks + " 备用）";
    }

    private String labelOf(String configured, String endpoint) {
        String lower = configured == null ? "" : configured.toLowerCase();
        if (lower.contains("modelarts")) {
            return "华为云 ModelArts Studio";
        }
        if (lower.contains("pangu") || lower.contains("盘古")) {
            return "华为云盘古大模型";
        }
        if (lower.contains("openai")) {
            return "OpenAI 兼容接口";
        }
        String endpointLower = endpoint == null ? "" : endpoint.toLowerCase();
        // 百炼走 OpenAI 兼容模式，只有地址能区分；不映射的话前端一律显示"OpenAI 兼容大模型"
        if (lower.contains("dashscope") || lower.contains("bailian")
                || endpointLower.contains("dashscope") || endpointLower.contains("aliyuncs")) {
            return "阿里云百炼";
        }
        if (endpointLower.contains("modelarts")) {
            return "华为云 ModelArts Studio";
        }
        if (endpointLower.contains("huaweicloud") || endpointLower.contains("myhuaweicloud")) {
            return "华为云大模型服务";
        }
        return "OpenAI 兼容大模型";
    }

    /**
     * 发起一次对话补全。主端点失败时按备用链切换，全部失败才抛错。
     *
     * @param messages    消息列表（role/content）
     * @param tools       Function Calling 工具定义，可为空
     * @param temperature 采样温度
     */
    public ChatResult chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                           double temperature) {
        return chat(messages, tools, temperature, false);
    }

    /**
     * 发起一次对话补全，可选择轻量模型。
     *
     * @param light 是否走轻量模型；未配置轻模型时自动回退主模型
     */
    public ChatResult chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                           double temperature, boolean light) {
        if (!isAvailable()) {
            throw new LlmException("大模型未启用或配置不完整");
        }
        calls.incrementAndGet();
        if (light) {
            lightCalls.incrementAndGet();
        } else {
            primaryCalls.incrementAndGet();
        }
        lastCallAt = LocalDateTime.now().format(TIME_FORMATTER);
        LlmException lastFailure = null;
        List<LlmProviderChain.Endpoint> candidates = orderedCandidates(light);
        for (int i = 0; i < candidates.size(); i++) {
            LlmProviderChain.Endpoint endpoint = candidates.get(i);
            try {
                ChatResult result = chatTracked(endpoint, messages, tools, temperature, light);
                // 空正文且没有工具调用属于「模型没输出」，按失败处理换下一个端点：
                // 直接返回空串会让上层拼出空白答复，用户侧表现为「点了没反应」
                if (result.content().isBlank()
                        && (result.toolCalls() == null || result.toolCalls().isEmpty())) {
                    throw new LlmException("大模型返回空内容（" + endpoint.label()
                            + "，finish_reason=" + blankToDefault(result.finishReason(), "unknown") + "）");
                }
                chain.recordSuccess(endpoint);
                if (i > 0) {
                    chain.recordFailover();
                    log.info("主模型不可用，已切换到备用端点 {} 并成功应答", endpoint.label());
                }
                successes.incrementAndGet();
                lastError = null;
                return result;
            } catch (Exception e) {
                failures.incrementAndGet();
                chain.recordFailure(endpoint, describe(e));
                lastError = describe(e);
                lastFailure = e instanceof LlmException llm ? llm : new LlmException("大模型调用失败：" + describe(e), e);
                // 轻量模型不可用时，先在原端点回退主模型，再考虑换端点
                if (light && lightFallbackToPrimary && !lightModel.isBlank() && endpoint.equals(chain.primary())) {
                    try {
                        ChatResult fallback = chatTracked(endpoint, messages, tools, temperature, false);
                        chain.recordSuccess(endpoint);
                        modelFallbacks.incrementAndGet();
                        successes.incrementAndGet();
                        lastError = null;
                        log.warn("轻量模型 {} 调用失败，已回退主模型 {} 并成功应答", lightModel, endpoint.model());
                        return fallback;
                    } catch (Exception fallbackError) {
                        lastError = describe(fallbackError);
                    }
                }
                if (i < candidates.size() - 1) {
                    log.warn("端点 {} 调用失败，切换下一备用源：{}", endpoint.label(), e.getMessage());
                }
            }
        }
        log.warn("全部大模型端点调用失败（每端点最多尝试 {} 次）：{}",
                Math.max(1, retry.getMaxAttempts()), describe(lastFailure));
        throw lastFailure == null ? new LlmException("大模型调用失败：无可用端点") : lastFailure;
    }

    private ChatResult doChat(LlmProviderChain.Endpoint endpoint, List<Map<String, Object>> messages,
                              List<Map<String, Object>> tools, double temperature, boolean light) throws Exception {
        long start = System.currentTimeMillis();
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", modelOf(endpoint, light));
            body.put("messages", messages);
            body.put("temperature", temperature);
            body.put("max_tokens", endpoint.maxTokens());
            body.put("stream", false);
            applySampling(body);
            // 只有显式配置才发送：普通对话模型不识别该字段，带上可能直接 400
            if (!reasoningEffort.isBlank()) {
                body.put("reasoning_effort", reasoningEffort);
            }
            if (tools != null && !tools.isEmpty()) {
                body.put("tools", tools);
                body.put("tool_choice", "auto");
            }

            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint.chatUrl()))
                    .timeout(Duration.ofSeconds(endpoint.timeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
            if (!endpoint.apiKey().isBlank()) {
                builder.header("Authorization", "Bearer " + endpoint.apiKey());
            }

            HttpResponse<String> response = withRetry("对话", () -> {
                attempts.incrementAndGet();
                HttpResponse<String> resp = httpClient.send(builder.build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() / 100 != 2) {
                    throw new LlmException("大模型接口返回 HTTP " + resp.statusCode()
                            + "：" + abbreviate(resp.body(), 160), null,
                            isRetryableStatus(resp.statusCode()));
                }
                return resp;
            });

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode message = root.path("choices").path(0).path("message");
            String content = message.path("content").asText("");
            // 推理模型把思考过程放在 reasoning_content，与最终答复分开；
            // 这里只解析不外露，供上层记录思考长度或做调试，避免把内部推理直接展示给家属。
            String reasoning = message.path("reasoning_content").asText("");
            List<ToolCall> toolCalls = parseToolCalls(message.path("tool_calls"));
            JsonNode usage = root.path("usage");

            long latency = System.currentTimeMillis() - start;
            totalLatency.addAndGet(latency);
            String trimmedContent = content == null ? "" : content.trim();
            String finishReason = root.path("choices").path(0).path("finish_reason").asText("");
            if ("length".equals(finishReason)) {
                // 截断的正文/JSON 会让上层解析失败并表现为「回答中途没了」，这里留痕便于定位
                log.warn("大模型输出达到 max_tokens 上限被截断（{}，chars={}）", endpoint.label(), trimmedContent.length());
            }
            return new ChatResult(trimmedContent, toolCalls,
                    usage.path("prompt_tokens").asInt(0), usage.path("completion_tokens").asInt(0),
                    latency, finishReason,
                    reasoning == null ? "" : reasoning.trim());
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException("大模型调用失败：" + describe(e), e);
        }
    }

    /**
     * 流式对话补全（OpenAI 兼容 SSE）。
     * <p>
     * 逐段解析 {@code data: {...}} 中的 delta.content，并通过回调实时推给前端；
     * 返回完整答复文本，便于写入会话记忆和审计。
     * <p>
     * 换源只在「一个字都还没推出去」时进行：已经推了片段再换模型，前端会出现两段拼接的回答。
     */
    public String streamChat(List<Map<String, Object>> messages, double temperature,
                             Consumer<String> onDelta) {
        return streamChat(messages, temperature, false, onDelta);
    }

    /** 流式调用，可选择轻量模型（短回答 / 润色等低复杂度场景） */
    public String streamChat(List<Map<String, Object>> messages, double temperature,
                             boolean light, Consumer<String> onDelta) {
        if (!isAvailable()) {
            throw new LlmException("大模型未启用或配置不完整");
        }
        calls.incrementAndGet();
        if (light) {
            lightCalls.incrementAndGet();
        } else {
            primaryCalls.incrementAndGet();
        }
        lastCallAt = LocalDateTime.now().format(TIME_FORMATTER);
        LlmException lastFailure = null;
        List<LlmProviderChain.Endpoint> candidates = orderedCandidates(light);
        for (int i = 0; i < candidates.size(); i++) {
            LlmProviderChain.Endpoint endpoint = candidates.get(i);
            boolean[] emitted = {false};
            Consumer<String> guarded = piece -> {
                emitted[0] = true;
                onDelta.accept(piece);
            };
            try {
                String content = streamTracked(endpoint, messages, temperature, light, guarded);
                // 一个字都没推出去就结束，也算空响应：交给下一端点，避免前端停在空白气泡上
                if (content.isBlank() && !emitted[0]) {
                    throw new LlmException("大模型流式返回空内容（" + endpoint.label() + "）");
                }
                chain.recordSuccess(endpoint);
                if (i > 0) {
                    chain.recordFailover();
                }
                successes.incrementAndGet();
                lastError = null;
                return content;
            } catch (Exception e) {
                failures.incrementAndGet();
                chain.recordFailure(endpoint, describe(e));
                lastError = describe(e);
                lastFailure = e instanceof LlmException llm
                        ? llm : new LlmException("大模型流式调用失败：" + describe(e), e);
                if (emitted[0]) {
                    // 已经推给用户的内容不能撤回，也不该再拼一段别的模型的回答
                    log.warn("流式输出中途失败（{}），已推送内容不重试：{}", endpoint.label(), e.getMessage());
                    throw lastFailure;
                }
                if (light && lightFallbackToPrimary && !lightModel.isBlank() && endpoint.equals(chain.primary())) {
                    try {
                        String content = streamTracked(endpoint, messages, temperature, false, onDelta);
                        chain.recordSuccess(endpoint);
                        modelFallbacks.incrementAndGet();
                        successes.incrementAndGet();
                        lastError = null;
                        log.warn("轻量模型流式调用失败，已回退主模型 {} 并成功应答", endpoint.model());
                        return content;
                    } catch (Exception fallbackError) {
                        lastError = describe(fallbackError);
                    }
                }
                if (i < candidates.size() - 1) {
                    log.warn("流式端点 {} 未产出内容即失败，切换备用源：{}", endpoint.label(), e.getMessage());
                }
            }
        }
        log.warn("全部大模型流式端点调用失败（每端点最多尝试 {} 次）：{}",
                Math.max(1, retry.getMaxAttempts()), describe(lastFailure));
        throw lastFailure == null ? new LlmException("大模型流式调用失败：无可用端点") : lastFailure;
    }

    private String doStreamChat(LlmProviderChain.Endpoint endpoint, List<Map<String, Object>> messages,
                                double temperature, boolean light, Consumer<String> onDelta) throws Exception {
        long start = System.currentTimeMillis();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", modelOf(endpoint, light));
        body.put("messages", messages);
        body.put("temperature", temperature);
        body.put("max_tokens", endpoint.maxTokens());
        body.put("stream", true);
        applySampling(body);

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint.chatUrl()))
                .timeout(Duration.ofSeconds(endpoint.timeoutSeconds()))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
        if (!endpoint.apiKey().isBlank()) {
            builder.header("Authorization", "Bearer " + endpoint.apiKey());
        }

        // 只重试「尚未吐出任何片段」的连接与状态码失败；读取中途断开不能重来，否则前端会看到拼接回答
        HttpResponse<InputStream> response = withRetry("流式对话", () -> {
            attempts.incrementAndGet();
            HttpResponse<InputStream> resp = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() / 100 != 2) {
                String error = new String(resp.body().readAllBytes(), StandardCharsets.UTF_8);
                throw new LlmException("大模型流式接口返回 HTTP " + resp.statusCode()
                        + "：" + abbreviate(error, 160), null, isRetryableStatus(resp.statusCode()));
            }
            return resp;
        });

        StringBuilder content = new StringBuilder();
        String finishReason = "";
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith(":") || !trimmed.startsWith("data:")) {
                    continue;
                }
                String data = trimmed.substring(5).trim();
                if (data.isEmpty()) {
                    continue;
                }
                if ("[DONE]".equals(data)) {
                    break;
                }
                JsonNode root = objectMapper.readTree(data);
                JsonNode choice = root.path("choices").path(0);
                JsonNode delta = choice.path("delta");
                String piece = delta.path("content").asText("");
                if (!piece.isEmpty()) {
                    content.append(piece);
                    onDelta.accept(piece);
                }
                // finish_reason 只在最后一个分片出现，记下来判断是否被 max_tokens 截断
                finishReason = choice.path("finish_reason").asText(finishReason);
            }
        }

        if ("length".equals(finishReason)) {
            log.warn("大模型流式输出达到 max_tokens 上限被截断（{}，chars={}）", endpoint.label(), content.length());
        }

        log.debug("大模型流式生成完成，chars={}，耗时={}ms", content.length(),
                System.currentTimeMillis() - start);
        return content.toString().trim();
    }

    /**
     * 按配置单价估算一次生成的成本；单价为 0 时返回 0（只统计 token）。
     * <p>结果为估算口径，不作为账单或结算依据。
     */
    public double estimatedCostOf(int promptTokens, int completionTokens) {
        return promptTokens * costPerMillionInput / 1_000_000.0
                + completionTokens * costPerMillionOutput / 1_000_000.0;
    }

    /**
     * 接入检测：逐个端点发一次最小请求，返回每个端点的耗时与真实回复片段。
     */
    public Map<String, Object> test() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", enabled);
        result.put("configured", isAvailable());
        result.put("provider", providerLabel());
        result.put("model", modelName());
        result.put("endpoint", chain.primary() == null ? "" : chain.primary().endpoint());
        if (!isAvailable()) {
            result.put("ok", false);
            result.put("message", !enabled
                    ? "大模型未启用：设置 AGENT_LLM_ENABLED=true 并配置 ModelArts Studio 地址与模型名"
                    : "配置不完整：请检查 AGENT_LLM_ENDPOINT、AGENT_LLM_MODEL");
            result.put("missing", missingConfig());
            return result;
        }
        List<Map<String, Object>> probes = new ArrayList<>();
        boolean anyOk = false;
        for (LlmProviderChain.Endpoint endpoint : chain.all()) {
            Map<String, Object> probe = new LinkedHashMap<>();
            probe.put("name", endpoint.label());
            probe.put("model", endpoint.model());
            try {
                ChatResult chat = doChat(endpoint, probeMessages(), List.of(), 0.1, false);
                chain.recordSuccess(endpoint);
                anyOk = true;
                probe.put("ok", true);
                probe.put("latencyMs", chat.latencyMs());
                probe.put("sample", abbreviate(chat.content(), 80));
            } catch (Exception e) {
                chain.recordFailure(endpoint, e.getMessage());
                probe.put("ok", false);
                probe.put("message", e.getMessage());
            }
            probes.add(probe);
        }
        result.put("ok", anyOk);
        result.put("providers", probes);
        result.put("message", anyOk
                ? "接入成功：" + providerLabel() + "，可用端点 " + probes.stream()
                        .filter(p -> Boolean.TRUE.equals(p.get("ok"))).count() + "/" + probes.size()
                : "全部端点不可用，请检查配置与网络");
        result.putAll(stats());
        return result;
    }

    private List<Map<String, Object>> probeMessages() {
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> system = new LinkedHashMap<>();
        system.put("role", "system");
        system.put("content", "你是华为云大模型接入检测助手，请用一句不超过 30 字的话确认服务可用。");
        messages.add(system);
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", "请回复：连接正常，可以开始照护问答。");
        messages.add(user);
        return messages;
    }

    /**
     * 调用状态与统计，供前端展示大模型可观测性。
     */
    public Map<String, Object> status() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", enabled);
        data.put("configured", isAvailable());
        data.put("provider", providerLabel());
        data.put("model", modelName());
        data.put("lightModel", lightModelName());
        data.put("reasoningEffort", reasoningEffort);
        data.put("endpoint", chain.primary() == null ? "" : chain.primary().endpoint());
        data.put("timeoutSeconds", chain.primary() == null ? 0 : chain.primary().timeoutSeconds());
        data.put("maxTokens", chain.primary() == null ? 0 : chain.primary().maxTokens());
        // 重试参数一并下发，便于前端与运维确认「瞬断重试」是否生效
        data.put("retry", Map.of("maxAttempts", Math.max(1, retry.getMaxAttempts()),
                "baseDelayMs", retry.getBaseDelayMs(), "maxDelayMs", retry.getMaxDelayMs()));
        data.put("missing", missingConfig());
        data.put("routing", routingInfo());
        data.put("models", modelSnapshots());
        data.put("providers", chain.snapshot());
        data.putAll(stats());
        return data;
    }

    /** 双模型路由配置与调用计数 */
    private Map<String, Object> routingInfo() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("strategy", routing);
        info.put("lightFallbackToPrimary", lightFallbackToPrimary);
        info.put("primaryCalls", primaryCalls.get());
        info.put("lightCalls", lightCalls.get());
        info.put("modelFallbacks", modelFallbacks.get());
        return info;
    }

    /** 双模型状态：主模型与轻量模型各自的可配置、可用与负载情况 */
    private List<Map<String, Object>> modelSnapshots() {
        List<Map<String, Object>> rows = new ArrayList<>();
        LlmProviderChain.Endpoint primary = chain.primary();
        if (primary == null) {
            return rows;
        }
        rows.add(modelRow("primary", primary.model(), primary));
        if (!lightModel.isBlank() && !lightModel.equals(primary.model())) {
            rows.add(modelRow("light", lightModel, primary));
        }
        return rows;
    }

    private Map<String, Object> modelRow(String role, String model, LlmProviderChain.Endpoint endpoint) {
        boolean light = "light".equals(role);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("role", role);
        row.put("model", model);
        row.put("endpoint", endpoint.endpoint());
        row.put("configured", !model.isBlank());
        row.put("cooling", chain.isCooling(endpoint));
        row.put("available", endpoint.usable() && !chain.isCooling(endpoint));
        AtomicInteger counter = inFlight.get(flightKey(endpoint, light));
        row.put("inFlight", counter == null ? 0 : counter.get());
        row.put("calls", light ? lightCalls.get() : primaryCalls.get());
        return row;
    }

    /** 候选端点排序：priority 保持配置顺序；least-inflight 按当前并发升序（稳定排序） */
    private List<LlmProviderChain.Endpoint> orderedCandidates(boolean light) {
        List<LlmProviderChain.Endpoint> list = new ArrayList<>(chain.candidates());
        if ("least-inflight".equalsIgnoreCase(routing)) {
            list.sort(Comparator.comparingInt(endpoint -> {
                AtomicInteger counter = inFlight.get(flightKey(endpoint, light));
                return counter == null ? 0 : counter.get();
            }));
        }
        return list;
    }

    private String flightKey(LlmProviderChain.Endpoint endpoint, boolean light) {
        return endpoint.label() + "|" + modelOf(endpoint, light);
    }

    private ChatResult chatTracked(LlmProviderChain.Endpoint endpoint, List<Map<String, Object>> messages,
                                   List<Map<String, Object>> tools, double temperature, boolean light)
            throws Exception {
        String key = flightKey(endpoint, light);
        inFlight.computeIfAbsent(key, ignored -> new AtomicInteger()).incrementAndGet();
        try {
            return doChat(endpoint, messages, tools, temperature, light);
        } finally {
            AtomicInteger counter = inFlight.get(key);
            if (counter != null) {
                counter.decrementAndGet();
            }
        }
    }

    private String streamTracked(LlmProviderChain.Endpoint endpoint, List<Map<String, Object>> messages,
                                 double temperature, boolean light, Consumer<String> onDelta) throws Exception {
        String key = flightKey(endpoint, light);
        inFlight.computeIfAbsent(key, ignored -> new AtomicInteger()).incrementAndGet();
        try {
            return doStreamChat(endpoint, messages, temperature, light, onDelta);
        } finally {
            AtomicInteger counter = inFlight.get(key);
            if (counter != null) {
                counter.decrementAndGet();
            }
        }
    }

    private Map<String, Object> stats() {
        long totalCalls = calls.get();
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("calls", totalCalls);
        stats.put("attempts", attempts.get());
        stats.put("successes", successes.get());
        stats.put("failures", failures.get());
        stats.put("failovers", chain.failovers());
        stats.put("activeProvider", chain.lastUsed());
        stats.put("avgLatencyMs", attempts.get() == 0 ? 0 : totalLatency.get() / attempts.get());
        stats.put("lastCallAt", lastCallAt);
        stats.put("lastError", lastError);
        return stats;
    }

    private List<String> missingConfig() {
        List<String> missing = new ArrayList<>();
        if (!enabled) {
            missing.add("AGENT_LLM_ENABLED=true");
        }
        LlmProviderChain.Endpoint primary = chain.primary();
        if (primary == null || primary.endpoint().isBlank()) {
            missing.add("AGENT_LLM_ENDPOINT（如 https://api.modelarts-maas.com/v1）");
        }
        if (primary == null || primary.model().isBlank()) {
            missing.add("AGENT_LLM_MODEL（如 pangu-chat 或 deepseek-v3）");
        }
        if (primary == null || primary.apiKey().isBlank()) {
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

    private String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    /**
     * 传输层瞬断重试（P0）：按指数退避重试可恢复的失败。
     * <p>
     * 触发条件只有两类：连接被重置/超时等 {@link IOException}，以及 429、5xx 等临时状态码。
     * 401/403/404 属于配置或权限问题，重试只会放大错误和费用，直接抛出交给上层降级或换源。
     * 每次尝试都会新建请求，避免复用连接池里的死连接。
     */
    private <T> T withRetry(String scene, RetryCall<T> action) throws Exception {
        int maxAttempts = Math.max(1, retry.getMaxAttempts());
        long baseDelay = Math.max(0, retry.getBaseDelayMs());
        long maxDelay = Math.max(baseDelay, retry.getMaxDelayMs());
        long delay = baseDelay;
        for (int attempt = 1; ; attempt++) {
            try {
                return action.call();
            } catch (Exception e) {
                if (attempt >= maxAttempts || !isRetryable(e)) {
                    throw e;
                }
                log.warn("大模型{}第 {}/{} 次尝试失败，{}ms 后重试：{}",
                        scene, attempt, maxAttempts, delay, describe(e));
                if (!sleep(delay)) {
                    // 线程被中断（应用关闭等）时不再继续等，直接抛出当前错误
                    throw e;
                }
                delay = Math.min(maxDelay, Math.max(delay, 1) * 2);
            }
        }
    }

    /** 是否属于可恢复失败：传输层异常或临时状态码 */
    private static boolean isRetryable(Exception e) {
        if (e instanceof LlmException llm) {
            return llm.retryable();
        }
        return e instanceof IOException;
    }

    /** 429 限流、408 超时与 5xx 视为临时故障；其余 4xx 是请求本身的问题，不重试 */
    private static boolean isRetryableStatus(int status) {
        return status == 408 || status == 429 || status >= 500;
    }

    private static boolean sleep(long millis) {
        if (millis <= 0) {
            return true;
        }
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 可重试的动作，允许抛出受检异常（HttpClient.send 的 IOException 等） */
    @FunctionalInterface
    private interface RetryCall<T> {
        T call() throws Exception;
    }

    /** 连接被拒这类异常 getMessage() 为 null，退回异常类型名，别让日志出现「失败：null」 */
    private static String describe(Exception e) {
        if (e == null) {
            return "unknown";
        }
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    /**
     * 采样参数：只在配置为正数时下发。
     * <p>
     * 各网关对非标准字段的容忍度不同（不识别会直接 400），因此用 0 表示「不发送」，
     * 由部署按实际模型能力开启。参考已验证组合：top_p 0.9 + repetition_penalty 1.15。
     */
    private void applySampling(Map<String, Object> body) {
        if (topP > 0) {
            body.put("top_p", topP);
        }
        if (repetitionPenalty > 0) {
            body.put("repetition_penalty", repetitionPenalty);
        }
        if (presencePenalty > 0) {
            body.put("presence_penalty", presencePenalty);
        }
    }

    private static String trim(String text) {
        return text == null ? "" : text.trim();
    }

    private static String blankToDefault(String text, String fallback) {
        return text == null || text.isBlank() ? fallback : text.trim();
    }

    /** 单次对话结果 */
    public record ChatResult(String content, List<ToolCall> toolCalls, int promptTokens,
                             int completionTokens, long latencyMs, String finishReason,
                             String reasoning) {
    }

    /** 模型返回的工具调用 */
    public record ToolCall(String id, String name, String arguments) {
    }

    /** 大模型调用异常 */
    public static class LlmException extends RuntimeException {

        /** 是否属于可重试的临时故障（429/5xx、传输层异常） */
        private final boolean retryable;

        public LlmException(String message) {
            this(message, null, false);
        }

        public LlmException(String message, Throwable cause) {
            this(message, cause, false);
        }

        public LlmException(String message, Throwable cause, boolean retryable) {
            super(message, cause);
            this.retryable = retryable;
        }

        public boolean retryable() {
            return retryable;
        }
    }
}
