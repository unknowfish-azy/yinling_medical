package com.example.ylysh.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * 大模型端点链：决定「这次调哪一家」，并记住哪家最近不稳。
 * <p>
 * 规则只有三条：
 * <ol>
 *   <li>健康端点按配置顺序优先，主端点先答；</li>
 *   <li>某端点连续失败达到阈值后进入冷却，冷却期内不再尝试，直接走下一家；</li>
 *   <li>若全部端点都在冷却，仍然按原顺序全部再试一次——宁可多花一次超时，
 *       也不要因为熔断把「还没死透」的服务直接判死。</li>
 * </ol>
 * 这个类是纯逻辑，时间通过 {@link LongSupplier} 注入，方便单测控制冷却窗口。
 */
public class LlmProviderChain {

    /** 一个可调用的模型端点 */
    public record Endpoint(String name, String endpoint, String apiKey, String model,
                           int timeoutSeconds, int maxTokens, String embeddingModel) {

        /** 地址与模型名都齐全才算可用 */
        public boolean usable() {
            return notBlank(endpoint) && notBlank(model);
        }

        public boolean supportsEmbedding() {
            return usable() && notBlank(embeddingModel);
        }

        public String chatUrl() {
            String url = endpoint.trim().replaceAll("/+$", "");
            return url.endsWith("/chat/completions") ? url : url + "/chat/completions";
        }

        public String embeddingUrl() {
            String url = endpoint.trim().replaceAll("/+$", "");
            return url.endsWith("/embeddings") ? url : url + "/embeddings";
        }

        public String label() {
            return notBlank(name) ? name : model;
        }

        private static boolean notBlank(String text) {
            return text != null && !text.isBlank();
        }
    }

    private final List<Endpoint> endpoints;
    private final int failureThreshold;
    private final long cooldownMillis;
    private final LongSupplier clock;

    private final Map<String, Integer> consecutiveFailures = new ConcurrentHashMap<>();
    private final Map<String, Long> coolingUntil = new ConcurrentHashMap<>();
    private final Map<String, String> lastError = new ConcurrentHashMap<>();
    private final AtomicInteger failovers = new AtomicInteger();
    private volatile String lastUsed;

    public LlmProviderChain(List<Endpoint> endpoints, int failureThreshold, int cooldownSeconds) {
        this(endpoints, failureThreshold, cooldownSeconds, System::currentTimeMillis);
    }

    public LlmProviderChain(List<Endpoint> endpoints, int failureThreshold, int cooldownSeconds,
                            LongSupplier clock) {
        this.endpoints = endpoints == null ? List.of() : endpoints.stream()
                .filter(Endpoint::usable)
                .toList();
        this.failureThreshold = Math.max(1, failureThreshold);
        this.cooldownMillis = Math.max(1, cooldownSeconds) * 1000L;
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    public boolean isEmpty() {
        return endpoints.isEmpty();
    }

    public List<Endpoint> all() {
        return endpoints;
    }

    public Endpoint primary() {
        return endpoints.isEmpty() ? null : endpoints.get(0);
    }

    /** 本次请求可尝试的端点，按优先级排列 */
    public List<Endpoint> candidates() {
        List<Endpoint> healthy = new ArrayList<>();
        List<Endpoint> cooling = new ArrayList<>();
        long now = clock.getAsLong();
        for (Endpoint endpoint : endpoints) {
            Long until = coolingUntil.get(endpoint.label());
            if (until != null && until > now) {
                cooling.add(endpoint);
            } else {
                healthy.add(endpoint);
            }
        }
        // 全在冷却时不再挑剔：按原顺序全试，失败也只是多一次超时
        return healthy.isEmpty() ? cooling : healthy;
    }

    /** 是否处于冷却窗口（供状态展示与测试） */
    public boolean isCooling(Endpoint endpoint) {
        Long until = coolingUntil.get(endpoint.label());
        return until != null && until > clock.getAsLong();
    }

    public void recordSuccess(Endpoint endpoint) {
        consecutiveFailures.remove(endpoint.label());
        coolingUntil.remove(endpoint.label());
        lastError.remove(endpoint.label());
        lastUsed = endpoint.label();
    }

    public void recordFailure(Endpoint endpoint, String error) {
        String key = endpoint.label();
        lastError.put(key, error == null ? "" : error);
        int count = consecutiveFailures.merge(key, 1, Integer::sum);
        if (count >= failureThreshold) {
            coolingUntil.put(key, clock.getAsLong() + cooldownMillis);
        }
    }

    /** 记一次「换了别的端点才成功」 */
    public void recordFailover() {
        failovers.incrementAndGet();
    }

    public int failovers() {
        return failovers.get();
    }

    public String lastUsed() {
        return lastUsed;
    }

    /** 供 /api/agent/llm/status 展示各端点健康度 */
    public List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> rows = new ArrayList<>();
        long now = clock.getAsLong();
        for (Endpoint endpoint : endpoints) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", endpoint.label());
            row.put("model", endpoint.model());
            row.put("endpoint", endpoint.endpoint());
            row.put("embedding", endpoint.supportsEmbedding());
            row.put("consecutiveFailures", consecutiveFailures.getOrDefault(endpoint.label(), 0));
            Long until = coolingUntil.get(endpoint.label());
            row.put("cooling", until != null && until > now);
            row.put("cooldownRemainSeconds", until == null || until <= now ? 0 : (until - now) / 1000);
            row.put("lastError", lastError.get(endpoint.label()));
            row.put("lastUsed", endpoint.label().equals(lastUsed));
            rows.add(row);
        }
        return rows;
    }
}
