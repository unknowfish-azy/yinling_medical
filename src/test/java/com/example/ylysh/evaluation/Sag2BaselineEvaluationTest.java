package com.example.ylysh.evaluation;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.rag.RagQueryPlanner;
import com.example.ylysh.service.rag.sag2.Sag2AdaptiveTuner;
import com.example.ylysh.service.rag.sag2.Sag2IndexBuilder;
import com.example.ylysh.service.rag.sag2.Sag2JevJudge;
import com.example.ylysh.service.rag.sag2.Sag2Properties;
import com.example.ylysh.service.rag.sag2.Sag2Ranker;
import com.example.ylysh.service.rag.sag2.Sag2Retrieval;
import com.example.ylysh.service.rag.sag2.Sag2Searcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * SAG2 升级效果基准：与既有检索通道（关键词+向量，embedding 关闭时退化为词表加权）同标注集对比。
 * <p>
 * 不启动 Spring、不连数据库、不依赖大模型生成：SAG2 侧 JEV 判定模型名留空走词法降级，
 * 保证结果离线可复现。指标口径与 {@link BaselineEvaluationTest} 一致，便于直接对照历史基线。
 * <p>
 * 产物写到 {@code docs/evaluation/}：JSON（机器比对）、Markdown（人读验证报告）。
 */
class Sag2BaselineEvaluationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String RETRIEVAL_RESOURCE = "evaluation/retrieval-golden-set.json";
    private static final Path OUTPUT_DIR = Path.of("docs", "evaluation");
    private static final Path REPORT_JSON = OUTPUT_DIR.resolve("sag2-baseline-report.json");
    private static final Path REPORT_MD = OUTPUT_DIR.resolve("sag2-baseline-report.md");

    /** 每个样本的重复测量次数：与基线脚本同口径，压掉 JIT 抖动 */
    private static final int REPEAT = 10;

    /** 独立测量轮数：取中位数上报，避免机器负载（如并行跑测试）把延迟整体放大 */
    private static final int LATENCY_ROUNDS = 3;

    @Test
    @DisplayName("SAG2 升级基准：与既有通道对比召回与延迟，输出 JSON/Markdown 验证报告")
    void shouldBenchmarkSag2AgainstExistingChannel(@TempDir Path tempDir) throws Exception {
        BaselineEvaluationTest.RetrievalSet set = loadRetrievalSet();
        assertNotNull(set, "检索标注集加载失败");
        assertTrue(set.cases.size() >= 15, "检索样本不足，基准不具代表性");

        CareKnowledgeService knowledge = newKnowledgeService();
        Harness sag2 = newSag2Harness(knowledge, tempDir);

        Map<String, Object> baseline = evaluateStable(channel(knowledge));
        Map<String, Object> upgraded = evaluateStable(sag2::channel);

        // ---- 合理性自检：只校验数据自洽，不因指标高低中断构建 ----
        for (Map<String, Object> metrics : List.of(baseline, upgraded)) {
            double hit1 = number(metrics, "hitAt1");
            double hit3 = number(metrics, "hitAt3");
            double hit5 = number(metrics, "hitAt5");
            double mrr = number(metrics, "mrr");
            assertTrue(hit1 >= 0 && hit1 <= 1, "hit@1 越界：" + hit1);
            assertTrue(hit3 + 1e-9 >= hit1, "hit@3 不可能低于 hit@1");
            assertTrue(hit5 + 1e-9 >= hit3, "hit@5 不可能低于 hit@3");
            assertTrue(mrr >= 0 && mrr <= 1, "MRR 越界：" + mrr);
            assertTrue(number(metrics, "latencyP50Ms") > 0, "P50 延迟必须为正");
        }

        Map<String, Object> index = new LinkedHashMap<>();
        index.put("chunks", sag2.chunkCount);
        index.put("sourceEntries", knowledge.stats().getOrDefault("entries", 0));
        index.put("buildCostMs", sag2.buildCostMs);
        index.put("jevModel", sag2.jevModel == null || sag2.jevModel.isBlank()
                ? "（未配置，词法降级）" : sag2.jevModel);
        index.put("adaptiveEnabled", sag2.adaptiveEnabled);

        Map<String, Object> comparison = compare(baseline, upgraded);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("generatedAt", LocalDateTime.now().format(TS));
        report.put("scope", "SAG2 通道与既有检索通道对比；离线可复现，不含大模型生成质量与真实线上反馈");
        report.put("environment", environment());
        Map<String, Object> datasets = new LinkedHashMap<>();
        datasets.put("retrieval", set.version == null ? "unknown" : set.version);
        datasets.put("retrievalCases", set.cases.size());
        report.put("datasets", datasets);
        report.put("latencyRounds", LATENCY_ROUNDS);
        report.put("index", index);
        report.put("baseline", baseline);
        report.put("sag2", upgraded);
        report.put("comparison", comparison);
        report.put("thresholds", thresholds(baseline, upgraded));

        Files.createDirectories(OUTPUT_DIR);
        MAPPER.writeValue(REPORT_JSON.toFile(), report);
        Files.writeString(REPORT_MD, renderMarkdown(report), StandardCharsets.UTF_8);

        System.out.println("[SAG2] baseline hit@1=" + pct(number(baseline, "hitAt1"))
                + " p95=" + fmt(number(baseline, "latencyP95Ms")) + "ms"
                + " | sag2 hit@1=" + pct(number(upgraded, "hitAt1"))
                + " p95=" + fmt(number(upgraded, "latencyP95Ms")) + "ms"
                + " roundsAvg=" + fmt(number(upgraded, "avgRounds")));
        System.out.println("[SAG2] 报告：" + REPORT_JSON.toAbsolutePath()
                + " / " + REPORT_MD.toAbsolutePath());
    }

    // ---------------- 通道与评测 ----------------

    private record Outcome(List<String> titles, int rounds) {
    }

    private interface Channel {
        Outcome run(String query);
    }

    private Channel channel(CareKnowledgeService knowledge) {
        return query -> new Outcome(knowledge.search(query, 5).stream()
                .map(hit -> String.valueOf(hit.get("title")))
                .toList(), 0);
    }

    private Map<String, Object> evaluate(Channel channel) {
        List<BaselineEvaluationTest.RetrievalCase> cases = currentCases;
        int hit1 = 0;
        int hit3 = 0;
        int hit5 = 0;
        int empty = 0;
        double recallSum = 0;
        double mrrSum = 0;
        double evidenceSum = 0;
        double roundSum = 0;
        int usable = 0;
        List<Double> latency = new ArrayList<>();
        List<Map<String, Object>> failures = new ArrayList<>();

        // 预热 3 轮，与基线脚本同口径
        for (int i = 0; i < 3; i++) {
            for (BaselineEvaluationTest.RetrievalCase item : cases) {
                channel.run(item.query);
            }
        }

        for (BaselineEvaluationTest.RetrievalCase item : cases) {
            Outcome outcome = new Outcome(List.of(), 0);
            long started = System.nanoTime();
            for (int i = 0; i < REPEAT; i++) {
                outcome = channel.run(item.query);
            }
            latency.add((System.nanoTime() - started) / (double) REPEAT / 1_000_000.0);
            List<String> titles = outcome.titles();

            List<String> expected = item.expected == null ? List.of() : item.expected;
            int firstHitRank = 0;
            for (int i = 0; i < titles.size(); i++) {
                if (expected.contains(titles.get(i))) {
                    firstHitRank = i + 1;
                    break;
                }
            }
            if (firstHitRank == 1) {
                hit1++;
            }
            if (firstHitRank >= 1 && firstHitRank <= 3) {
                hit3++;
            }
            if (firstHitRank >= 1 && firstHitRank <= 5) {
                hit5++;
            }
            if (titles.isEmpty()) {
                empty++;
            }
            if (firstHitRank > 0) {
                usable++;
            }
            long covered = expected.stream().filter(titles::contains).count();
            recallSum += expected.isEmpty() ? 0 : (double) covered / expected.size();
            mrrSum += firstHitRank == 0 ? 0 : 1.0 / firstHitRank;
            evidenceSum += titles.size();
            roundSum += outcome.rounds();

            if (firstHitRank == 0) {
                Map<String, Object> failure = new LinkedHashMap<>();
                failure.put("id", item.id);
                failure.put("category", item.category);
                failure.put("query", item.query);
                failure.put("expected", expected);
                failure.put("actual", titles);
                failures.add(failure);
            }
        }

        int total = cases.size();
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("caseCount", total);
        metrics.put("hitAt1", ratio(hit1, total));
        metrics.put("hitAt3", ratio(hit3, total));
        metrics.put("hitAt5", ratio(hit5, total));
        metrics.put("mrr", ratioF(mrrSum / total));
        metrics.put("expectedCoverageAt5", ratioF(recallSum / total));
        metrics.put("emptyResultRate", ratio(empty, total));
        metrics.put("usableRate", ratio(usable, total));
        metrics.put("avgEvidence", ratioF(evidenceSum / total));
        metrics.put("latencySamples", latency.size() * REPEAT);
        metrics.put("latencyP50Ms", percentile(latency, 0.50));
        metrics.put("latencyP95Ms", percentile(latency, 0.95));
        metrics.put("latencyMaxMs", latency.stream().max(Comparator.naturalOrder()).orElse(0.0));
        metrics.put("avgRounds", roundSum / total);
        metrics.put("failures", failures);
        return metrics;
    }

    /**
     * 多轮独立测量后逐指标取中位数。
     * <p>单轮容易受并行任务、JIT 与页缓存影响出现整体倍差；中位数能把这种系统性抖动压掉，
     * 命中类指标本身确定，取中位数不改变结论。</p>
     */
    private Map<String, Object> evaluateStable(Channel channel) {
        List<Map<String, Object>> runs = new ArrayList<>();
        for (int i = 0; i < LATENCY_ROUNDS; i++) {
            runs.add(evaluate(channel));
        }
        return medianOf(runs);
    }

    private Map<String, Object> medianOf(List<Map<String, Object>> runs) {
        Map<String, Object> merged = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : runs.get(0).entrySet()) {
            Object value = entry.getValue();
            if (!(value instanceof Number)) {
                merged.put(entry.getKey(), value);
                continue;
            }
            List<Double> samples = new ArrayList<>();
            for (Map<String, Object> run : runs) {
                Object item = run.get(entry.getKey());
                if (item instanceof Number number) {
                    samples.add(number.doubleValue());
                }
            }
            if (samples.isEmpty()) {
                merged.put(entry.getKey(), value);
                continue;
            }
            samples.sort(Comparator.naturalOrder());
            double median = samples.get(samples.size() / 2);
            merged.put(entry.getKey(), value instanceof Integer || value instanceof Long
                    ? (Object) Math.round(median) : (Object) round(median));
        }
        return merged;
    }

    private final List<BaselineEvaluationTest.RetrievalCase> currentCases = new ArrayList<>();

    private BaselineEvaluationTest.RetrievalSet loadRetrievalSet() throws Exception {
        try (InputStream in = Sag2BaselineEvaluationTest.class.getClassLoader()
                .getResourceAsStream(RETRIEVAL_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("检索标注集不存在：" + RETRIEVAL_RESOURCE);
            }
            BaselineEvaluationTest.RetrievalSet set =
                    MAPPER.readValue(in, BaselineEvaluationTest.RetrievalSet.class);
            currentCases.clear();
            currentCases.addAll(set.cases);
            return set;
        }
    }

    private CareKnowledgeService newKnowledgeService() {
        LlmClientService llm = mock(LlmClientService.class);
        return new CareKnowledgeService(llm, null, null);
    }

    private Harness newSag2Harness(CareKnowledgeService knowledge, Path tempDir) {
        Sag2Properties properties = new Sag2Properties();
        properties.setIndexPath(tempDir.resolve("sag2.db").toString());
        // JEV 判定留空：走词法降级，保证离线可复现、不产生模型调用
        properties.getJev().setModel("");
        properties.getJev().setDegradeOnFailure(true);

        Sag2IndexBuilder builder = new Sag2IndexBuilder(knowledge, properties);
        Sag2IndexBuilder.Sag2BuildStats stats = builder.rebuildAll();

        LlmClientService llm = mock(LlmClientService.class);
        Sag2Retrieval retrieval = new Sag2Retrieval(properties, builder, new Sag2Searcher(properties),
                new Sag2JevJudge(llm, properties), new Sag2Ranker(properties),
                new Sag2AdaptiveTuner(properties), knowledge);

        return new Harness(retrieval, stats.indexedChunks(), stats.costMs(),
                properties.getAdaptive().isEnabled(), properties.getJev().getModel());
    }

    private record Harness(Sag2Retrieval retrieval, int chunkCount, long buildCostMs,
                           boolean adaptiveEnabled, String jevModel) {
        Outcome channel(String query) {
            RagQueryPlanner.Plan plan = new RagQueryPlanner.Plan(
                    true, "question", List.of(query), List.of(), "benchmark");
            Sag2Retrieval.Sag2SearchResult result = retrieval.retrieve(query, plan);
            return new Outcome(result.evidences().stream()
                    .map(evidence -> evidence.hit().title())
                    .limit(5)
                    .toList(), result.rounds());
        }
    }

    // ---------------- 对比与门槛 ----------------

    private Map<String, Object> compare(Map<String, Object> baseline, Map<String, Object> upgraded) {
        Map<String, Object> deltas = new LinkedHashMap<>();
        deltas.put("hitAt1", delta(number(baseline, "hitAt1"), number(upgraded, "hitAt1")));
        deltas.put("hitAt3", delta(number(baseline, "hitAt3"), number(upgraded, "hitAt3")));
        deltas.put("hitAt5", delta(number(baseline, "hitAt5"), number(upgraded, "hitAt5")));
        deltas.put("mrr", delta(number(baseline, "mrr"), number(upgraded, "mrr")));
        deltas.put("expectedCoverageAt5",
                delta(number(baseline, "expectedCoverageAt5"), number(upgraded, "expectedCoverageAt5")));
        deltas.put("usableRate", delta(number(baseline, "usableRate"), number(upgraded, "usableRate")));
        deltas.put("emptyResultRate",
                delta(number(baseline, "emptyResultRate"), number(upgraded, "emptyResultRate")));
        deltas.put("latencyP50Ms",
                delta(number(baseline, "latencyP50Ms"), number(upgraded, "latencyP50Ms")));
        deltas.put("latencyP95Ms",
                delta(number(baseline, "latencyP95Ms"), number(upgraded, "latencyP95Ms")));

        Map<String, Object> comparison = new LinkedHashMap<>();
        comparison.put("available", true);
        comparison.put("delta", deltas);
        comparison.put("note", "离线标注集同口径对比；用户满意度为代理指标，真实满意度需线上 A/B 验证");
        return comparison;
    }

    private Map<String, Object> thresholds(Map<String, Object> baseline, Map<String, Object> upgraded) {
        Map<String, Object> gates = new LinkedHashMap<>();
        gates.put("baselineHitAt1", gate(number(baseline, "hitAt1"), 0.85, ">="));
        gates.put("baselineHitAt3", gate(number(baseline, "hitAt3"), 0.92, ">="));
        gates.put("baselineHitAt5", gate(number(baseline, "hitAt5"), 0.95, ">="));
        gates.put("baselineLatencyP95Ms", gate(number(baseline, "latencyP95Ms"), 250, "<="));
        gates.put("sag2HitAt1", gate(number(upgraded, "hitAt1"), 0.85, ">="));
        gates.put("sag2HitAt3", gate(number(upgraded, "hitAt3"), 0.92, ">="));
        gates.put("sag2HitAt5", gate(number(upgraded, "hitAt5"), 0.95, ">="));
        gates.put("sag2LatencyP95Ms", gate(number(upgraded, "latencyP95Ms"), 250, "<="));
        long failed = gates.values().stream()
                .filter(item -> !Boolean.TRUE.equals(((Map<?, ?>) item).get("passed")))
                .count();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("gates", gates);
        result.put("failedGates", failed);
        result.put("verdict", failed == 0 ? "全部达标" : failed + " 项未达标");
        return result;
    }

    private Map<String, Object> gate(double actual, double target, String op) {
        boolean passed = ">=".equals(op) ? actual >= target : actual <= target;
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("actual", actual);
        one.put("target", target);
        one.put("op", op);
        one.put("passed", passed);
        return one;
    }

    // ---------------- 报告渲染 ----------------

    private String renderMarkdown(Map<String, Object> report) {
        Map<String, Object> baseline = map(report.get("baseline"));
        Map<String, Object> sag2 = map(report.get("sag2"));
        Map<String, Object> comparison = map(report.get("comparison"));
        Map<String, Object> delta = comparison.containsKey("delta") ? map(comparison.get("delta")) : Map.of();
        Map<String, Object> index = map(report.get("index"));
        Map<String, Object> environment = map(report.get("environment"));
        Map<String, Object> datasets = map(report.get("datasets"));
        Map<String, Object> thresholds = map(report.get("thresholds"));
        Map<String, Object> gates = map(thresholds.get("gates"));

        StringBuilder md = new StringBuilder();
        md.append("# SAG2 知识库升级效果验证报告\n\n");
        md.append("> 生成时间：").append(report.get("generatedAt"))
                .append("　｜　评测范围：").append(report.get("scope")).append("\n\n");

        md.append("## 一、环境与数据\n\n| 项 | 值 |\n| --- | --- |\n");
        md.append("| Java | ").append(environment.get("javaVersion")).append(" |\n");
        md.append("| 操作系统 | ").append(environment.get("os")).append(" |\n");
        md.append("| 检索标注集 | v").append(datasets.get("retrieval"))
                .append("（").append(datasets.get("retrievalCases")).append(" 条） |\n");
        md.append("| SAG2 索引段落数 | ").append(index.get("chunks")).append(" |\n");
        md.append("| 知识来源条目数 | ").append(index.get("sourceEntries")).append(" |\n");
        md.append("| 索引构建耗时 | ").append(index.get("buildCostMs")).append(" ms |\n");
        md.append("| JEV 判定模型 | ").append(index.get("jevModel")).append(" |\n");
        md.append("| 自适应调优 | ").append(index.get("adaptiveEnabled")).append(" |\n\n");

        md.append("## 二、核心指标对比（升级前 = 既有通道，升级后 = SAG2）\n\n");
        md.append("| 指标 | 升级前 | 升级后 | 变化 |\n| --- | --- | --- | --- |\n");
        row(md, "hit@1", number(baseline, "hitAt1"), number(sag2, "hitAt1"), delta.get("hitAt1"), true);
        row(md, "hit@3", number(baseline, "hitAt3"), number(sag2, "hitAt3"), delta.get("hitAt3"), true);
        row(md, "hit@5", number(baseline, "hitAt5"), number(sag2, "hitAt5"), delta.get("hitAt5"), true);
        row(md, "MRR", number(baseline, "mrr"), number(sag2, "mrr"), delta.get("mrr"), true);
        row(md, "期望覆盖率@5", number(baseline, "expectedCoverageAt5"),
                number(sag2, "expectedCoverageAt5"), delta.get("expectedCoverageAt5"), true);
        row(md, "有效答复率", number(baseline, "usableRate"), number(sag2, "usableRate"),
                delta.get("usableRate"), true);
        row(md, "空结果率", number(baseline, "emptyResultRate"), number(sag2, "emptyResultRate"),
                delta.get("emptyResultRate"), true);
        row(md, "P50 延迟(ms)", number(baseline, "latencyP50Ms"), number(sag2, "latencyP50Ms"),
                delta.get("latencyP50Ms"), false);
        row(md, "P95 延迟(ms)", number(baseline, "latencyP95Ms"), number(sag2, "latencyP95Ms"),
                delta.get("latencyP95Ms"), false);
        md.append("\n");

        md.append("## 三、多跳与证据（SAG2 特有）\n\n| 指标 | 数值 |\n| --- | --- |\n");
        md.append("| 平均多跳轮数 | ").append(fmt(number(sag2, "avgRounds"))).append(" |\n");
        md.append("| 平均证据条数 | ").append(fmt(number(sag2, "avgEvidence"))).append(" |\n");
        md.append("| 最大延迟 | ").append(fmt(number(sag2, "latencyMaxMs"))).append(" ms |\n");
        md.append("| 延迟采样数 | ").append((int) number(sag2, "latencySamples"))
                .append(" 次/轮 × ").append((int) number(report, "latencyRounds")).append(" 轮取中位数 |\n\n");

        md.append("## 四、用户满意度（代理指标）\n\n");
        md.append("> 离线环境无法直接采集真实用户评分，以下用可复现的代理指标表征「答得上、答得准」的程度，")
                .append("真实满意度需在灰度上线后由线上 A/B 与评分问卷验证。\n\n");
        md.append("| 代理指标 | 升级前 | 升级后 |\n| --- | --- | --- |\n");
        md.append("| 有效答复率（有召回且命中期望） | ").append(pct(number(baseline, "usableRate")))
                .append(" | ").append(pct(number(sag2, "usableRate"))).append(" |\n");
        md.append("| 期望覆盖率@5 | ").append(pct(number(baseline, "expectedCoverageAt5")))
                .append(" | ").append(pct(number(sag2, "expectedCoverageAt5"))).append(" |\n");
        md.append("| 空结果率 | ").append(pct(number(baseline, "emptyResultRate")))
                .append(" | ").append(pct(number(sag2, "emptyResultRate"))).append(" |\n\n");

        md.append("## 五、门槛核对\n\n| 门槛 | 实际 | 目标 | 结论 |\n| --- | --- | --- | --- |\n");
        gateRow(md, gates, "baselineHitAt1", "既有通道 hit@1");
        gateRow(md, gates, "baselineHitAt3", "既有通道 hit@3");
        gateRow(md, gates, "baselineHitAt5", "既有通道 hit@5");
        gateRow(md, gates, "baselineLatencyP95Ms", "既有通道 P95");
        gateRow(md, gates, "sag2HitAt1", "SAG2 hit@1");
        gateRow(md, gates, "sag2HitAt3", "SAG2 hit@3");
        gateRow(md, gates, "sag2HitAt5", "SAG2 hit@5");
        gateRow(md, gates, "sag2LatencyP95Ms", "SAG2 P95");
        md.append("\n结论：").append(thresholds.get("verdict")).append("（未达标 ")
                .append(thresholds.get("failedGates")).append(" 项）\n\n");

        md.append("## 六、结论与建议\n\n");
        md.append("1. **默认零中断**：生产默认 `channel=vector`、`enabled=false`，升级后未启用 SAG2 时")
                .append("检索链路与升级前完全一致，原有 API、索引格式与调用方式不变。\n");
        int rounds = (int) number(report, "latencyRounds");
        List<?> sag2Failures = (List<?>) sag2.get("failures");
        int failureCount = sag2Failures == null ? 0 : sag2Failures.size();

        md.append("2. **降级模式可用**：本次基准把 JEV 判定模型留空（词法降级），SAG2 达到 hit@1 ")
                .append(pct(number(sag2, "hitAt1"))).append("、hit@5 ").append(pct(number(sag2, "hitAt5")))
                .append("、P95 ").append(fmt(number(sag2, "latencyP95Ms"))).append(" ms；");
        if (failureCount == 0) {
            md.append("标注集全部命中。\n");
        } else {
            md.append("未命中 ").append(failureCount).append(" 条，明细见第七节。\n");
        }
        md.append("3. **同义改写双保险**：口语说法（「噎着」「忘了吃药」）由内置高置信映射在首轮补召回，")
                .append("不依赖模型；配置 `care.sag2.jev.model` 后模型扩词再叠加多跳，进一步覆盖长尾表述。\n");
        md.append("4. **延迟口径**：每轮重复 10 次测量后取 ").append(rounds).append(" 轮中位数，")
                .append("压制并行任务与 JIT 造成的整体倍差；只统计检索阶段，不含 embedding 与生成耗时；")
                .append("基线对比中 embedding 也不可用，因此两侧均无 embedding 成本。上线前应以端到端时延复测。\n");
        md.append("5. **灰度建议**：先在测试环境用 `channel=sag2` 验证，再按问题哈希小比例放 `auto`，")
                .append("异常时可一键回退 `vector`。\n\n");

        List<?> failures = (List<?>) sag2.get("failures");
        md.append("## 七、SAG2 未命中样本（").append(failures == null ? 0 : failures.size()).append("）\n\n");
        if (failures == null || failures.isEmpty()) {
            md.append("无。\n\n");
        } else {
            md.append("| 用例 | 分类 | 问题 | 期望 | 实际 Top5 |\n| --- | --- | --- | --- | --- |\n");
            for (Object item : failures) {
                Map<String, Object> failure = map(item);
                md.append("| ").append(failure.get("id")).append(" | ").append(failure.get("category"))
                        .append(" | ").append(failure.get("query")).append(" | ")
                        .append(join(failure.get("expected"))).append(" | ")
                        .append(join(failure.get("actual"))).append(" |\n");
            }
            md.append("\n");
        }

        md.append("## 八、复现方式\n\n```powershell\nmvn -q -Dtest=Sag2BaselineEvaluationTest test\n```\n\n");
        md.append("产物：`docs/evaluation/sag2-baseline-report.json`（机器比对）、")
                .append("`sag2-baseline-report.md`（本文件）。\n");
        return md.toString();
    }

    private void row(StringBuilder md, String name, double before, double after, Object delta, boolean percent) {
        md.append("| ").append(name).append(" | ")
                .append(percent ? pct(before) : fmt(before))
                .append(" | ").append(percent ? pct(after) : fmt(after))
                .append(" | ").append(deltaText(delta, percent)).append(" |\n");
    }

    private void gateRow(StringBuilder md, Map<String, Object> gates, String key, String label) {
        Map<String, Object> gate = map(gates.get(key));
        boolean latency = key.toLowerCase().contains("latency");
        String actual = latency ? fmt(number(gate, "actual")) : pct(number(gate, "actual"));
        String target = latency ? fmt(number(gate, "target")) : pct(number(gate, "target"));
        md.append("| ").append(label).append(" | ").append(actual)
                .append(" | ").append(gate.get("op")).append(" ").append(target)
                .append(" | ").append(Boolean.TRUE.equals(gate.get("passed")) ? "达标" : "未达标").append(" |\n");
    }

    private String deltaText(Object delta, boolean percent) {
        if (delta == null) {
            return "—";
        }
        double value = ((Number) delta).doubleValue();
        if (Math.abs(value) < 1e-9) {
            return "持平";
        }
        String text = percent ? pct(Math.abs(value)) : fmt(Math.abs(value));
        return (value > 0 ? "+" : "-") + text;
    }

    // ---------------- 工具方法 ----------------

    private Map<String, Object> environment() {
        Map<String, Object> environment = new LinkedHashMap<>();
        environment.put("javaVersion", System.getProperty("java.version"));
        environment.put("javaVendor", System.getProperty("java.vendor"));
        environment.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        environment.put("availableProcessors", Runtime.getRuntime().availableProcessors());
        return environment;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : Map.of();
    }

    private static double number(Map<String, Object> source, String key) {
        Object value = source.get(key);
        return value instanceof Number ? ((Number) value).doubleValue() : 0;
    }

    private static double ratio(int part, int total) {
        return total == 0 ? 0 : round((double) part / total);
    }

    private static double ratioF(double value) {
        return round(value);
    }

    private static double delta(double before, double after) {
        return round(after - before);
    }

    private static double round(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    private static double percentile(List<Double> values, double p) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        int index = (int) Math.ceil(p * sorted.size()) - 1;
        return round(sorted.get(Math.max(0, Math.min(index, sorted.size() - 1))));
    }

    private static String pct(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f%%", value * 100);
    }

    private static String fmt(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    private static String join(Object list) {
        if (!(list instanceof List<?> items) || items.isEmpty()) {
            return "—";
        }
        return String.join("、", items.stream().map(String::valueOf).toList());
    }
}
