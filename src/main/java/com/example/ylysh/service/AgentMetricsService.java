package com.example.ylysh.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 智能体业务指标：接入 Actuator/Prometheus 后可直接抓取。
 * <p>
 * 关注四类信号：SSE 活跃连接与完成情况、TTS 缓存命中/降级、工具调用耗时、用户反馈。
 * 指标统一以 agent.* 命名，便于在 Grafana 中与系统指标放在同一看板。
 */
@Service
public class AgentMetricsService {

    private final MeterRegistry registry;
    private final AtomicInteger activeStreams = new AtomicInteger();
    private final Counter ttsCached;
    private final Counter ttsFresh;
    private final Counter ttsFailed;
    private final Counter feedbackUp;
    private final Counter feedbackDown;
    private final Counter answerCacheHit;
    private final Counter answerCacheMiss;
    private final DistributionSummary toolExposure;
    private final Counter toolTrimmed;
    private final Counter toolDuplicate;
    private final Counter inputInjection;

    public AgentMetricsService(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("agent.stream.active", activeStreams, AtomicInteger::get)
                .description("当前活跃的 SSE 流式问答连接数")
                .register(registry);
        registry.counter("agent.stream.started", "result", "started");
        this.ttsCached = Counter.builder("agent.tts.synthesize")
                .tag("source", "cache").register(registry);
        this.ttsFresh = Counter.builder("agent.tts.synthesize")
                .tag("source", "cloud").register(registry);
        this.ttsFailed = Counter.builder("agent.tts.synthesize")
                .tag("source", "fallback").register(registry);
        this.feedbackUp = Counter.builder("agent.feedback").tag("rating", "up").register(registry);
        this.feedbackDown = Counter.builder("agent.feedback").tag("rating", "down").register(registry);
        this.answerCacheHit = Counter.builder("agent.answer.cache").tag("result", "hit").register(registry);
        this.answerCacheMiss = Counter.builder("agent.answer.cache").tag("result", "miss").register(registry);
        this.toolExposure = DistributionSummary.builder("agent.tools.exposed")
                .description("单次下发给模型的工具数量")
                .register(registry);
        this.toolTrimmed = registry.counter("agent.tool.trimmed");
        this.toolDuplicate = registry.counter("agent.tool.duplicate");
        this.inputInjection = registry.counter("agent.input.injection");
    }

    public void streamStarted() {
        activeStreams.incrementAndGet();
        registry.counter("agent.stream.started", "result", "started").increment();
    }

    public void streamFinished(boolean success) {
        activeStreams.decrementAndGet();
        registry.counter("agent.stream.finished", "result", success ? "success" : "error").increment();
    }

    public void ttsSynthesized(boolean cached) {
        (cached ? ttsCached : ttsFresh).increment();
    }

    public void ttsFallback() {
        ttsFailed.increment();
    }

    public void recordToolCall(String toolName, long durationMs) {
        Timer.builder("agent.tool.duration")
                .tag("tool", toolName == null ? "unknown" : toolName)
                .publishPercentiles(0.5, 0.95)
                .register(registry)
                .record(durationMs, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    public void feedback(String rating) {
        if ("up".equals(rating)) {
            feedbackUp.increment();
        } else if ("down".equals(rating)) {
            feedbackDown.increment();
        }
    }

    /** 答复缓存命中率：省下的模型调用量可直接在 Grafana 上看 */
    public void answerCache(boolean hit) {
        if (hit) {
            answerCacheHit.increment();
        } else {
            answerCacheMiss.increment();
        }
    }

    /**
     * 工具裁剪效果：单次下发的工具数与是否发生裁剪。
     * 工具总量接近一百个，这条指标能直接看出渐进式披露到底省了多少。
     */
    public void toolExposed(int selected, int candidates) {
        toolExposure.record(Math.max(0, selected));
        if (selected < candidates) {
            toolTrimmed.increment();
        }
    }

    /** 模型重复调用同一工具同一参数：说明 ReAct 原地打转，需要关注提示词或工具描述 */
    public void toolDuplicate() {
        toolDuplicate.increment();
    }

    /** 用户输入命中疑似提示注入：用于观察异常输入，不阻断正常咨询 */
    public void inputInjection() {
        inputInjection.increment();
    }
}
