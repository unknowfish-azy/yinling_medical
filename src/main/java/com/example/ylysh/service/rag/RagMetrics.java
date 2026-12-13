package com.example.ylysh.service.rag;

import lombok.Data;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;

/**
 * RAG 链路指标：幻觉率、知识库匹配度、端到端延迟，以及 GraphRAG 的检索决策指标。
 * <p>
 * 口径说明（阈值验收以这些口径为准）：
 * <ul>
 *   <li><b>幻觉率</b> = 1 − 有依据答复占比。没有命中却强行作答、或自校验未通过且未被修订的答复计为无依据；</li>
 *   <li><b>匹配度</b> = 带溯源标注的答复占比（答案末尾能对应到具体知识条目）；</li>
 *   <li><b>无效检索率</b> = (无命中检索次数 + 重复重试次数) / 总检索尝试次数；</li>
 *   <li><b>链路完整率</b> = 完整证据路径 / 全部图谱路径；<b>图谱命中率</b> = 用到图谱证据的问答占比；</li>
 *   <li><b>延迟</b> = 从收到问题到答案组装完成的毫秒数，含检索、嵌入与一次大模型调用。</li>
 * </ul>
 * 只做进程内聚合，不落库；重启清零。离线评测另有 {@code FactConsistencyScorer} 做逐条打分。
 */
@Data
@Component
public class RagMetrics {

    /** 延迟样本上限：足够看近期分布，又不会无限增长 */
    private static final int LATENCY_SAMPLES = 1000;

    private final LongAdder answers = new LongAdder();
    private final LongAdder grounded = new LongAdder();
    private final LongAdder cited = new LongAdder();
    private final LongAdder llmAnswers = new LongAdder();
    private final LongAdder latencyTotal = new LongAdder();
    private final AtomicLong maxLatency = new AtomicLong();
    private final Deque<Long> latencies = new ArrayDeque<>();

    /** 自主检索指标：决策分布、尝试次数、图谱使用与链路完整性 */
    private final LongAdder retrievalCalls = new LongAdder();
    private final LongAdder skipped = new LongAdder();
    private final LongAdder rewritten = new LongAdder();
    private final LongAdder insufficient = new LongAdder();
    private final LongAdder attemptsTotal = new LongAdder();
    private final LongAdder invalidAttempts = new LongAdder();
    private final LongAdder graphHits = new LongAdder();
    private final LongAdder pathsTotal = new LongAdder();
    private final LongAdder pathsComplete = new LongAdder();
    private final LongAdder sourcedAnswers = new LongAdder();

    /** 多路召回指标：Multi-Query 与 HyDE 各自的使用次数 */
    private final LongAdder expansionCalls = new LongAdder();
    private final LongAdder hydeCalls = new LongAdder();

    /** 生成用量：token 与成本（单价为 0 时成本恒为 0，只统计 token） */
    private final LongAdder promptTokens = new LongAdder();
    private final LongAdder completionTokens = new LongAdder();
    private final DoubleAdder totalCostUnits = new DoubleAdder();

    /**
     * 一次问答用到了多路召回：规划器给出的改写词各跑一路（Multi-Query），或用假设答案补一路（HyDE）。
     *
     * @param hydeUsed 本次是否真的生成了假设答案
     */
    public void recordExpansion(boolean hydeUsed) {
        expansionCalls.increment();
        if (hydeUsed) {
            hydeCalls.increment();
        }
    }

    public void record(boolean groundedAnswer, boolean citationPresent, boolean fromLlm, long latencyMs) {
        record(groundedAnswer, citationPresent, citationPresent, fromLlm, latencyMs);
    }

    /**
     * 完整口径：额外区分「溯源标注存在」与「引用可回溯到 chunkKey」。
     *
     * @param sourcedAnswer 引用里是否带 chunkKey（图谱命中还带 snippet）
     */
    public void record(boolean groundedAnswer, boolean citationPresent, boolean sourcedAnswer,
                       boolean fromLlm, long latencyMs) {
        answers.increment();
        if (groundedAnswer) {
            grounded.increment();
        }
        if (citationPresent) {
            cited.increment();
        }
        if (sourcedAnswer) {
            sourcedAnswers.increment();
        }
        if (fromLlm) {
            llmAnswers.increment();
        }
        latencyTotal.add(Math.max(latencyMs, 0));
        maxLatency.accumulateAndGet(Math.max(latencyMs, 0), Math::max);
        synchronized (latencies) {
            latencies.addLast(Math.max(latencyMs, 0));
            while (latencies.size() > LATENCY_SAMPLES) {
                latencies.removeFirst();
            }
        }
    }

    /**
     * 一次问答的检索决策：是否使用图谱、路径总数与完整路径数。
     *
     * @param decision SKIP / RETRIEVE / REWRITE / INSUFFICIENT
     * @param attempts 本次问答实际检索尝试次数
     */
    public void recordRetrieval(String decision, int attempts, boolean graphUsed,
                                int paths, int completePaths) {
        retrievalCalls.increment();
        attemptsTotal.add(Math.max(attempts, 0));
        switch (decision == null ? "" : decision) {
            case "SKIP" -> skipped.increment();
            case "REWRITE" -> rewritten.increment();
            case "INSUFFICIENT" -> insufficient.increment();
            default -> {
            }
        }
        if (graphUsed) {
            graphHits.increment();
        }
        pathsTotal.add(Math.max(paths, 0));
        pathsComplete.add(Math.max(completePaths, 0));
    }

    /** 无效检索尝试：无命中或重复改写被阻止，用于无效检索率分子 */
    public void recordInvalidAttempt() {
        invalidAttempts.increment();
    }

    /**
     * 一次生成调用的用量：token 与成本。未走大模型时传 0。
     *
     * @param costUnits 按配置单价估算的成本；单价未配置时为 0
     */
    public void recordUsage(int promptTokens, int completionTokens, double costUnits) {
        this.promptTokens.add(Math.max(promptTokens, 0));
        this.completionTokens.add(Math.max(completionTokens, 0));
        if (costUnits > 0) {
            totalCostUnits.add(costUnits);
        }
    }

    /** 最近一批调用的延迟分位数与均值 */
    public Map<String, Object> snapshot() {
        long total = answers.sum();
        double avg = total == 0 ? 0 : round(latencyTotal.sum() / (double) total);
        double p95;
        synchronized (latencies) {
            p95 = percentile(latencies, 95);
        }
        double groundedRate = ratio(grounded.sum(), total);
        double citationRate = ratio(cited.sum(), total);
        long calls = retrievalCalls.sum();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("answers", total);
        data.put("groundedRate", groundedRate);
        data.put("hallucinationRate", round(1.0 - groundedRate));
        data.put("citationRate", citationRate);
        data.put("llmAnswerRate", ratio(llmAnswers.sum(), total));
        data.put("avgLatencyMs", avg);
        data.put("p95LatencyMs", p95);
        data.put("maxLatencyMs", maxLatency.get());
        data.put("retrievalCalls", calls);
        data.put("skipRate", ratio(skipped.sum(), calls));
        data.put("rewriteRate", ratio(rewritten.sum(), calls));
        data.put("insufficientRate", ratio(insufficient.sum(), calls));
        data.put("invalidRetrievalRate", ratio(invalidAttempts.sum(), attemptsTotal.sum()));
        data.put("avgAttempts", calls == 0 ? 0 : round(attemptsTotal.sum() / (double) calls));
        data.put("graphHitRate", ratio(graphHits.sum(), calls));
        data.put("chainCompleteRate", ratio(pathsComplete.sum(), pathsTotal.sum()));
        data.put("sourceTraceRate", ratio(sourcedAnswers.sum(), total));
        data.put("expansionRate", ratio(expansionCalls.sum(), calls));
        data.put("hydeRate", ratio(hydeCalls.sum(), calls));
        long llmTotal = llmAnswers.sum();
        data.put("promptTokens", promptTokens.sum());
        data.put("completionTokens", completionTokens.sum());
        data.put("avgPromptTokens", llmTotal == 0 ? 0 : round(promptTokens.sum() / (double) llmTotal));
        data.put("avgCompletionTokens", llmTotal == 0 ? 0 : round(completionTokens.sum() / (double) llmTotal));
        data.put("totalCostUnits", round(totalCostUnits.sum()));
        data.put("avgCostUnits", llmTotal == 0 ? 0 : round(totalCostUnits.sum() / llmTotal));
        return data;
    }

    private static double percentile(Deque<Long> samples, int percent) {
        if (samples.isEmpty()) {
            return 0;
        }
        long[] sorted = samples.stream().mapToLong(Long::longValue).sorted().toArray();
        int index = (int) Math.ceil(percent / 100.0 * sorted.length) - 1;
        return round(sorted[Math.max(0, Math.min(index, sorted.length - 1))]);
    }

    private static double ratio(long part, long total) {
        return total == 0 ? 0 : round(part / (double) total);
    }

    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }
}
