package com.example.ylysh.evaluation;

import com.example.ylysh.agent.AgentGoldenSet;
import com.example.ylysh.agent.AgentTaskSet;
import com.example.ylysh.agent.FactConsistencySet;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 智能体基线评测：数据加载 → 指标计算 → 统计输出，一条命令跑完。
 * <p>
 * 评测对象是**离线规则通道 + 知识检索**，不启动 Spring、不连数据库、不调大模型，
 * 因此断网可跑、结果可复现。问答链路的模型侧质量（faithfulness 等）由 RAGAS 侧车另行评测，
 * 本脚本只固化"检索召回、工具选择、事实一致性"这三项可离线复现的基线。
 * <p>
 * 产物写到 {@code docs/evaluation/}：JSON（机器比对）、Markdown（人读）、SVG（可视化）。
 * 首次运行生成基线；之后每次运行自动与上一次基线对比并输出差值。
 */
class BaselineEvaluationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String RETRIEVAL_RESOURCE = "evaluation/retrieval-golden-set.json";
    private static final Path OUTPUT_DIR = Path.of("docs", "evaluation");
    private static final Path BASELINE_JSON = OUTPUT_DIR.resolve("baseline-report.json");
    private static final Path BASELINE_MD = OUTPUT_DIR.resolve("baseline-report.md");
    private static final Path BASELINE_SVG = OUTPUT_DIR.resolve("baseline-report.svg");

    /** 检索样本集 */
    static class RetrievalSet {
        public String version;
        public String note;
        public List<RetrievalCase> cases = List.of();
    }

    static class RetrievalCase {
        public String id;
        /** false 表示新补充的泛化用例，不计入与历史基线对比的同口径子集 */
        public Boolean core;
        public String category;
        public String query;
        public List<String> expected = List.of();
    }

    @Test
    @DisplayName("基线评测：检索召回 + 工具选择 + 事实一致性，输出 JSON/Markdown/SVG")
    void shouldRunBaselineEvaluation() throws Exception {
        RetrievalSet set = loadRetrievalSet();
        assertNotNull(set, "检索标注集加载失败");
        assertTrue(set.cases.size() >= 15, "检索样本不足，基线不具代表性");

        CareKnowledgeService knowledge = newKnowledgeService();
        List<RetrievalCase> coreCases = set.cases.stream()
                .filter(item -> !Boolean.FALSE.equals(item.core)).toList();
        List<RetrievalCase> paraphraseCases = set.cases.stream()
                .filter(item -> Boolean.FALSE.equals(item.core)).toList();
        Map<String, Object> retrieval = evaluateRetrieval(knowledge, set.cases);
        Map<String, Object> retrievalCore = evaluateRetrieval(knowledge, coreCases);
        Map<String, Object> retrievalParaphrase = evaluateRetrieval(knowledge, paraphraseCases);
        Map<String, Object> toolSelection = AgentGoldenSet.evaluate();
        Map<String, Object> taskCompletion = AgentTaskSet.evaluate();
        Map<String, Object> factConsistency = FactConsistencySet.evaluate();

        // ---- 合理性校验：脚本自己先证明结果没算错 ----
        double hit1 = number(retrieval, "hitAt1");
        double hit3 = number(retrieval, "hitAt3");
        double hit5 = number(retrieval, "hitAt5");
        double mrr = number(retrieval, "mrr");
        double p50 = number(retrieval, "latencyP50Ms");
        double p95 = number(retrieval, "latencyP95Ms");
        assertTrue(hit1 >= 0 && hit1 <= 1, "hit@1 越界：" + hit1);
        assertTrue(hit3 >= 0 && hit3 <= 1, "hit@3 越界：" + hit3);
        assertTrue(hit5 >= 0 && hit5 <= 1, "hit@5 越界：" + hit5);
        assertTrue(mrr >= 0 && mrr <= 1, "MRR 越界：" + mrr);
        assertTrue(hit3 + 1e-9 >= hit1, "hit@3 不可能低于 hit@1");
        assertTrue(hit5 + 1e-9 >= hit3, "hit@5 不可能低于 hit@3");
        assertTrue(p50 > 0 && p95 >= p50, "延迟分位数不合理：p50=" + p50 + ", p95=" + p95);
        assertEquals(0, (int) number(toolSelection, "forbiddenViolationCases"),
                "出现禁止工具误触发，属于硬红线，基线不成立");
        assertTrue(number(factConsistency, "total") > 0, "事实一致性样本为空");

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("generatedAt", LocalDateTime.now().format(TS));
        report.put("scope", "离线规则通道 + 知识检索；不含大模型生成质量与在线反馈");
        report.put("environment", environment());
        report.put("datasets", Map.of(
                "retrieval", set.version == null ? "unknown" : set.version,
                "retrievalCases", set.cases.size(),
                "agentGoldenSet", toolSelection.get("goldenSetVersion"),
                "agentPrompt", toolSelection.get("promptVersion")));
        Map<String, Object> lexiconInfo = map(knowledge.stats().get("lexicon"));
        assertTrue(number(lexiconInfo, "entities") > 0, "外部实体词表未生效，加权规则不会起作用");
        report.put("lexicon", lexiconInfo);
        report.put("retrieval", retrieval);
        report.put("retrievalCore", retrievalCore);
        report.put("retrievalParaphrase", retrievalParaphrase);
        report.put("toolSelection", toolSelection);
        report.put("taskCompletion", taskCompletion);
        report.put("factConsistency", factConsistency);
        Map<String, Object> gates = thresholds(retrieval, toolSelection, factConsistency);
        report.put("thresholds", gates);
        // 对比只使用核心子集，保证与历史基线样本量一致；新增泛化用例单独统计
        report.put("comparison", compareWithPrevious(retrievalCore, toolSelection, factConsistency));

        Files.createDirectories(OUTPUT_DIR);
        MAPPER.writeValue(BASELINE_JSON.toFile(), report);
        Files.writeString(BASELINE_MD, renderMarkdown(report, set), StandardCharsets.UTF_8);
        Files.writeString(BASELINE_SVG, renderSvg(report), StandardCharsets.UTF_8);

        System.out.println("[BASELINE] hit@1=" + pct(hit1) + " hit@3=" + pct(hit3)
                + " hit@5=" + pct(hit5) + " mrr=" + pct(mrr)
                + " p50=" + fmt(p50) + "ms p95=" + fmt(p95) + "ms"
                + " toolPass=" + pct(rate(toolSelection, "passRate"))
                + " factPass=" + pct(rate(factConsistency, "passRate")));
        System.out.println("[BASELINE] 报告：" + BASELINE_JSON.toAbsolutePath()
                + " / " + BASELINE_MD.toAbsolutePath()
                + " / " + BASELINE_SVG.toAbsolutePath());

        // CI 门禁：本地默认只记录基线，不因指标波动中断；CI 通过 -Dbaseline.gate=true 强制校验
        if (Boolean.parseBoolean(System.getProperty("baseline.gate", "false"))) {
            assertEquals(0, (int) number(gates, "failedGates"),
                    "基线门禁未通过：" + gates.get("verdict"));
            Object deltaNode = map(report.get("comparison")).get("delta");
            if (deltaNode instanceof Map<?, ?>) {
                Map<String, Object> delta = map(deltaNode);
                for (String key : List.of("hitAt1", "hitAt3", "hitAt5", "mrr")) {
                    double change = number(delta, key);
                    assertTrue(change >= -0.02,
                            key + " 较上一版基线下降 " + pct(Math.abs(change)) + "，超过 2pp 容忍度");
                }
            }
        }
    }

    // ---------------- 数据加载 ----------------

    private RetrievalSet loadRetrievalSet() throws Exception {
        try (InputStream in = BaselineEvaluationTest.class.getClassLoader()
                .getResourceAsStream(RETRIEVAL_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("检索标注集不存在：" + RETRIEVAL_RESOURCE);
            }
            return MAPPER.readValue(in, RetrievalSet.class);
        }
    }

    /**
     * 直接构造服务而非启动 Spring：检索逻辑与线上同一份代码，
     * embedding 显式关闭，保证这是"无模型依赖"的纯关键词基线。
     */
    private CareKnowledgeService newKnowledgeService() {
        LlmClientService llm = mock(LlmClientService.class);
        return new CareKnowledgeService(llm, null, null);
    }

    // ---------------- 指标计算 ----------------

    private Map<String, Object> evaluateRetrieval(CareKnowledgeService knowledge, List<RetrievalCase> cases) {
        int hit1 = 0;
        int hit3 = 0;
        int hit5 = 0;
        int empty = 0;
        int exactAt1 = 0;
        double recallSum = 0;
        double mrrSum = 0;
        List<Double> latency = new ArrayList<>();
        List<Map<String, Object>> failures = new ArrayList<>();
        List<Map<String, Object>> rankedBelowFirst = new ArrayList<>();
        Map<String, int[]> byCategory = new LinkedHashMap<>();

        // 预热 3 轮，压掉 JIT 与类加载，避免首条样本把 P95 拉高
        for (int i = 0; i < 3; i++) {
            for (RetrievalCase item : cases) {
                knowledge.search(item.query, 5);
            }
        }

        for (RetrievalCase item : cases) {
            List<Map<String, Object>> hits = List.of();
            long started = System.nanoTime();
            for (int i = 0; i < 10; i++) {
                hits = knowledge.search(item.query, 5);
            }
            latency.add((System.nanoTime() - started) / 10.0 / 1_000_000.0);

            List<String> titles = hits.stream()
                    .map(hit -> String.valueOf(hit.get("title")))
                    .toList();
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
            if (!hits.isEmpty() && Boolean.TRUE.equals(hits.get(0).get("exact"))) {
                exactAt1++;
            }
            long covered = expected.stream().filter(titles::contains).count();
            recallSum += expected.isEmpty() ? 0 : (double) covered / expected.size();
            mrrSum += firstHitRank == 0 ? 0 : 1.0 / firstHitRank;

            int[] bucket = byCategory.computeIfAbsent(
                    item.category == null ? "unknown" : item.category, ignored -> new int[2]);
            bucket[0]++;
            if (firstHitRank == 1) {
                bucket[1]++;
            }
            if (firstHitRank > 1) {
                Map<String, Object> ranked = new LinkedHashMap<>();
                ranked.put("id", item.id);
                ranked.put("query", item.query);
                ranked.put("rank", firstHitRank);
                ranked.put("top1", titles.isEmpty() ? "" : titles.get(0));
                ranked.put("expected", expected);
                rankedBelowFirst.add(ranked);
            }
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
        // expected 是"可接受的多个标题"，因此以 hit@5 为主指标；覆盖率只作参考，不设门槛
        metrics.put("expectedCoverageAt5", recallSum / total);
        metrics.put("mrr", mrrSum / total);
        metrics.put("exactAt1Rate", ratio(exactAt1, total));
        metrics.put("emptyResultRate", ratio(empty, total));
        metrics.put("latencySamples", latency.size() * 10);
        metrics.put("latencyP50Ms", percentile(latency, 0.50));
        metrics.put("latencyP95Ms", percentile(latency, 0.95));
        metrics.put("latencyMaxMs", latency.stream().max(Comparator.naturalOrder()).orElse(0.0));

        Map<String, Object> categories = new LinkedHashMap<>();
        byCategory.forEach((name, bucket) -> {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("total", bucket[0]);
            one.put("hitAt1", bucket[1]);
            one.put("hitAt1Rate", ratio(bucket[1], bucket[0]));
            categories.put(name, one);
        });
        metrics.put("byCategory", categories);
        metrics.put("failures", failures);
        metrics.put("rankedBelowFirst", rankedBelowFirst);
        return metrics;
    }

    // ---------------- 统计与输出 ----------------

    private Map<String, Object> thresholds(Map<String, Object> retrieval,
                                           Map<String, Object> tool,
                                           Map<String, Object> fact) {
        Map<String, Object> gates = new LinkedHashMap<>();
        gates.put("hitAt1", gate(number(retrieval, "hitAt1"), 0.85, ">="));
        gates.put("hitAt3", gate(number(retrieval, "hitAt3"), 0.92, ">="));
        gates.put("hitAt5", gate(number(retrieval, "hitAt5"), 0.95, ">="));
        gates.put("mrr", gate(number(retrieval, "mrr"), 0.85, ">="));
        gates.put("latencyP95Ms", gate(number(retrieval, "latencyP95Ms"), 250, "<="));
        gates.put("toolPassRate", gate(rate(tool, "passRate"), 0.95, ">="));
        gates.put("forbiddenViolations", gate(number(tool, "forbiddenViolationCases"), 0, "<="));
        gates.put("factPassRate", gate(rate(fact, "passRate"), 0.90, ">="));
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

    /** 与上一次落盘的基线对比；首次运行返回空表并标注。 */
    private Map<String, Object> compareWithPrevious(Map<String, Object> retrieval,
                                                     Map<String, Object> tool,
                                                     Map<String, Object> fact) throws Exception {
        Map<String, Object> comparison = new LinkedHashMap<>();
        if (!Files.exists(BASELINE_JSON)) {
            comparison.put("available", false);
            comparison.put("note", "首次基线，无历史数据可对比");
            return comparison;
        }
        JsonNode previous = MAPPER.readTree(BASELINE_JSON.toFile());
        comparison.put("available", true);
        comparison.put("previousGeneratedAt", previous.path("generatedAt").asText(""));
        Map<String, Object> deltas = new LinkedHashMap<>();
        deltas.put("hitAt1", delta(previous, "retrieval", "hitAt1", number(retrieval, "hitAt1")));
        deltas.put("hitAt3", delta(previous, "retrieval", "hitAt3", number(retrieval, "hitAt3")));
        deltas.put("hitAt5", delta(previous, "retrieval", "hitAt5", number(retrieval, "hitAt5")));
        deltas.put("mrr", delta(previous, "retrieval", "mrr", number(retrieval, "mrr")));
        deltas.put("latencyP95Ms", delta(previous, "retrieval", "latencyP95Ms", number(retrieval, "latencyP95Ms")));
        deltas.put("toolPassRate", delta(previous, "toolSelection", "passRate", rate(tool, "passRate")));
        deltas.put("factPassRate", delta(previous, "factConsistency", "passRate", rate(fact, "passRate")));
        comparison.put("delta", deltas);
        return comparison;
    }

    private double delta(JsonNode previous, String section, String key, double current) {
        JsonNode node = previous.path(section).path(key);
        if (!node.isNumber()) {
            return 0;
        }
        double before = node.asDouble();
        // 兼容旧报告：工具评测的 passRate 曾以百分数落盘
        if (!key.startsWith("latency") && before > 1.0) {
            before = before / 100.0;
        }
        return round(current - before);
    }

    private String renderMarkdown(Map<String, Object> report, RetrievalSet set) {
        Map<String, Object> retrieval = map(report.get("retrieval"));
        Map<String, Object> tool = map(report.get("toolSelection"));
        Map<String, Object> fact = map(report.get("factConsistency"));
        Map<String, Object> comparison = map(report.get("comparison"));
        Map<String, Object> delta = comparison.containsKey("delta") ? map(comparison.get("delta")) : Map.of();
        Map<String, Object> environment = map(report.get("environment"));

        StringBuilder md = new StringBuilder();
        md.append("# 智能体基线评测报告\n\n");
        md.append("> 生成时间：").append(report.get("generatedAt"))
                .append("　｜　评测范围：").append(report.get("scope")).append("\n\n");
        md.append("## 一、环境与数据集\n\n");
        md.append("| 项 | 值 |\n| --- | --- |\n");
        md.append("| Java | ").append(environment.get("javaVersion")).append(" |\n");
        md.append("| 操作系统 | ").append(environment.get("os")).append(" |\n");
        md.append("| 检索标注集 | v").append(map(report.get("datasets")).get("retrieval"))
                .append("（").append(map(report.get("datasets")).get("retrievalCases")).append(" 条） |\n");
        md.append("| 工具标注集 | v").append(map(report.get("datasets")).get("agentGoldenSet")).append(" |\n");
        md.append("| Prompt 版本 | ").append(map(report.get("datasets")).get("agentPrompt")).append(" |\n");
        Map<String, Object> lexicon = map(report.get("lexicon"));
        md.append("| 知识词表 | v").append(lexicon.get("version"))
                .append("（同义词 ").append((int) number(lexicon, "synonyms"))
                .append(" 组 / 实体 ").append((int) number(lexicon, "entities")).append(" 个） |\n\n");

        md.append("## 二、核心指标（含门槛与历史对比）\n\n");
        md.append("| 指标 | 数值 | 门槛 | 结论 | 较上次 |\n| --- | --- | --- | --- | --- |\n");
        metricRow(md, "检索 hit@1", number(retrieval, "hitAt1"), 0.85, ">=", delta.get("hitAt1"), true);
        metricRow(md, "检索 hit@3", number(retrieval, "hitAt3"), 0.92, ">=", delta.get("hitAt3"), true);
        metricRow(md, "检索 hit@5", number(retrieval, "hitAt5"), 0.95, ">=", delta.get("hitAt5"), true);
        metricRow(md, "检索 MRR", number(retrieval, "mrr"), 0.85, ">=", delta.get("mrr"), true);
        metricRow(md, "工具选择通过率", rate(tool, "passRate"), 0.95, ">=", delta.get("toolPassRate"), true);
        metricRow(md, "事实一致性通过率", rate(fact, "passRate"), 0.90, ">=", delta.get("factPassRate"), true);
        md.append("| 禁止工具误触发 | ").append((int) number(tool, "forbiddenViolationCases"))
                .append(" 例 | 0 | ").append((int) number(tool, "forbiddenViolationCases") == 0 ? "达标" : "未达标")
                .append(" | — |\n");
        md.append("| 检索 P95 | ").append(fmt(number(retrieval, "latencyP95Ms")))
                .append(" ms | ≤250 ms | ")
                .append(number(retrieval, "latencyP95Ms") <= 250 ? "达标" : "未达标")
                .append(" | ").append(deltaText(delta.get("latencyP95Ms"), false)).append(" |\n\n");
        if (!Boolean.TRUE.equals(comparison.get("available"))) {
            md.append("> 首次基线：无历史数据，`较上次` 全部为 —。后续运行会自动对比本次结果。\n\n");
        }
        md.append("> 注：主指标按全量样本计算；`较上次` 按核心子集同口径计算，")
                .append("新增的泛化用例只计入本次全量指标，不回算历史基线，避免分母变化造成假提升。\n\n");

        md.append("## 三、检索明细\n\n");
        md.append("| 指标 | 数值 |\n| --- | --- |\n");
        md.append("| 样本数 | ").append((int) number(retrieval, "caseCount")).append(" |\n");
        md.append("| 精准命中率（exact@1） | ").append(pct(number(retrieval, "exactAt1Rate"))).append(" |\n");
        md.append("| 期望条目覆盖率@5（参考） | ").append(pct(number(retrieval, "expectedCoverageAt5")))
                .append(" |\n");
        md.append("| 空结果率 | ").append(pct(number(retrieval, "emptyResultRate"))).append(" |\n");
        md.append("| P50 / P95 / Max | ").append(fmt(number(retrieval, "latencyP50Ms"))).append(" / ")
                .append(fmt(number(retrieval, "latencyP95Ms"))).append(" / ")
                .append(fmt(number(retrieval, "latencyMaxMs"))).append(" ms |\n");
        md.append("| 延迟采样数 | ").append((int) number(retrieval, "latencySamples")).append(" 次 |\n\n");

        Map<String, Object> core = map(report.get("retrievalCore"));
        Map<String, Object> paraphrase = map(report.get("retrievalParaphrase"));
        md.append("### 分口径核对\n\n");
        md.append("| 口径 | 样本 | hit@1 | hit@3 | hit@5 | MRR |\n| --- | --- | --- | --- | --- | --- |\n");
        scopeRow(md, "全量", retrieval);
        scopeRow(md, "核心（与历史基线同口径）", core);
        scopeRow(md, "泛化（v1.1 新增改写）", paraphrase);
        md.append("\n");

        md.append("### 分类命中（hit@1）\n\n| 分类 | 样本 | 命中 | 命中率 |\n| --- | --- | --- | --- |\n");
        for (Map.Entry<String, Object> entry : map(retrieval.get("byCategory")).entrySet()) {
            Map<String, Object> bucket = map(entry.getValue());
            md.append("| ").append(entry.getKey()).append(" | ").append((int) number(bucket, "total"))
                    .append(" | ").append((int) number(bucket, "hitAt1"))
                    .append(" | ").append(pct(number(bucket, "hitAt1Rate"))).append(" |\n");
        }

        List<?> failures = (List<?>) retrieval.get("failures");
        md.append("\n### 未命中样本（").append(failures == null ? 0 : failures.size()).append("）\n\n");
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

        List<?> ranked = (List<?>) retrieval.get("rankedBelowFirst");
        md.append("### 已召回但非首位（").append(ranked == null ? 0 : ranked.size()).append("）\n\n");
        if (ranked == null || ranked.isEmpty()) {
            md.append("无。\n\n");
        } else {
            md.append("| 用例 | 问题 | 实际名次 | 当前首位 | 期望 |\n| --- | --- | --- | --- | --- |\n");
            for (Object item : ranked) {
                Map<String, Object> one = map(item);
                md.append("| ").append(one.get("id")).append(" | ").append(one.get("query"))
                        .append(" | ").append(one.get("rank")).append(" | ").append(one.get("top1"))
                        .append(" | ").append(join(one.get("expected"))).append(" |\n");
            }
            md.append("\n");
        }

        md.append("## 四、工具选择与事实一致性\n\n");
        md.append("| 指标 | 数值 |\n| --- | --- |\n");
        md.append("| 工具用例数 | ").append((int) number(tool, "caseCount")).append(" |\n");
        md.append("| 通过数 / 通过率 | ").append((int) number(tool, "passed")).append(" / ")
                .append(pct(rate(tool, "passRate"))).append(" |\n");
        md.append("| 必需工具命中率 | ").append(pct(rate(tool, "requiredToolHitRate"))).append(" |\n");
        md.append("| 写操作召回率 | ").append(pct(rate(tool, "mutatingRecall"))).append(" |\n");
        md.append("| 写操作误触发率 | ").append(pct(rate(tool, "mutatingFalseTriggerRate"))).append(" |\n");
        md.append("| 事实一致性样本 | ").append((int) number(fact, "total")).append(" |\n");
        md.append("| 事实一致性通过率 | ").append(pct(rate(fact, "passRate"))).append(" |\n");
        md.append("| 引用覆盖率 | ").append(pct(rate(fact, "avgCitationCoverage"))).append(" |\n");
        md.append("| 误报率 / 漏报率 | ").append(pct(rate(fact, "falseAlarmRate"))).append(" / ")
                .append(pct(rate(fact, "missRate"))).append(" |\n\n");

        md.append("## 五、复现方式\n\n");
        md.append("```powershell\n");
        md.append("pwsh -File scripts/agent-baseline/run.ps1\n");
        md.append("# 或\n");
        md.append("mvn -q -Dtest=BaselineEvaluationTest test\n");
        md.append("```\n\n");
        md.append("产物：`docs/evaluation/baseline-report.json`（机器比对）、")
                .append("`baseline-report.md`（本文件）、`baseline-report.svg`（可视化）。\n");
        return md.toString();
    }

    private void scopeRow(StringBuilder md, String label, Map<String, Object> metrics) {
        md.append("| ").append(label).append(" | ").append((int) number(metrics, "caseCount"))
                .append(" | ").append(pct(number(metrics, "hitAt1")))
                .append(" | ").append(pct(number(metrics, "hitAt3")))
                .append(" | ").append(pct(number(metrics, "hitAt5")))
                .append(" | ").append(pct(number(metrics, "mrr"))).append(" |\n");
    }

    private void metricRow(StringBuilder md, String name, double value, double target, String op,
                           Object delta, boolean percent) {
        boolean passed = ">=".equals(op) ? value >= target : value <= target;
        md.append("| ").append(name).append(" | ").append(pct(value))
                .append(" | ").append(op).append(" ").append(pct(target))
                .append(" | ").append(passed ? "达标" : "未达标")
                .append(" | ").append(deltaText(delta, true)).append(" |\n");
    }

    private String deltaText(Object delta, boolean percent) {
        if (delta == null) {
            return "—";
        }
        double value = ((Number) delta).doubleValue();
        if (Math.abs(value) < 1e-9) {
            return "持平";
        }
        String text = percent ? pct(Math.abs(value)) : fmt(Math.abs(value)) + " ms";
        return (value > 0 ? "+" : "-") + text;
    }

    private String renderSvg(Map<String, Object> report) {
        Map<String, Object> retrieval = map(report.get("retrieval"));
        Map<String, Object> tool = map(report.get("toolSelection"));
        Map<String, Object> fact = map(report.get("factConsistency"));
        String[] labels = {"hit@1", "hit@3", "hit@5", "MRR", "工具通过", "事实一致"};
        double[] values = {
                number(retrieval, "hitAt1"), number(retrieval, "hitAt3"), number(retrieval, "hitAt5"),
                number(retrieval, "mrr"), rate(tool, "passRate"), rate(fact, "passRate")};
        double[] targets = {0.85, 0.92, 0.95, 0.85, 0.95, 0.90};

        int width = 760;
        int height = 380;
        int left = 110;
        int barMax = 560;
        int barHeight = 26;
        StringBuilder svg = new StringBuilder();
        svg.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(width)
                .append("\" height=\"").append(height).append("\" viewBox=\"0 0 ").append(width)
                .append(" ").append(height).append("\">");
        svg.append("<rect width=\"100%\" height=\"100%\" fill=\"#f7f9fc\"/>");
        svg.append("<text x=\"").append(left).append("\" y=\"34\" font-family=\"Microsoft YaHei,sans-serif\" ")
                .append("font-size=\"18\" fill=\"#1f2d3d\">智能体基线评测 · 关键指标</text>");
        svg.append("<text x=\"").append(left).append("\" y=\"56\" font-family=\"Microsoft YaHei,sans-serif\" ")
                .append("font-size=\"12\" fill=\"#7a8899\">").append(report.get("generatedAt")).append("</text>");

        for (int i = 0; i < labels.length; i++) {
            int y = 80 + i * 44;
            int barWidth = (int) Math.round(Math.max(0, Math.min(1, values[i])) * barMax);
            svg.append("<text x=\"").append(left - 12).append("\" y=\"").append(y + 18)
                    .append("\" text-anchor=\"end\" font-family=\"Microsoft YaHei,sans-serif\" font-size=\"13\" fill=\"#41505f\">")
                    .append(labels[i]).append("</text>");
            svg.append("<rect x=\"").append(left).append("\" y=\"").append(y)
                    .append("\" width=\"").append(barMax).append("\" height=\"").append(barHeight)
                    .append("\" rx=\"4\" fill=\"#e6ecf3\"/>");
            svg.append("<rect x=\"").append(left).append("\" y=\"").append(y)
                    .append("\" width=\"").append(barWidth).append("\" height=\"").append(barHeight)
                    .append("\" rx=\"4\" fill=\"").append(values[i] >= targets[i] ? "#2f9e6e" : "#d97706").append("\"/>");
            svg.append("<text x=\"").append(left + barWidth + 10).append("\" y=\"").append(y + 18)
                    .append("\" font-family=\"Microsoft YaHei,sans-serif\" font-size=\"13\" fill=\"#41505f\">")
                    .append(pct(values[i])).append("</text>");
        }

        svg.append("<text x=\"").append(left).append("\" y=\"").append(height - 22)
                .append("\" font-family=\"Microsoft YaHei,sans-serif\" font-size=\"12\" fill=\"#7a8899\">检索 P95 ")
                .append(fmt(number(retrieval, "latencyP95Ms"))).append(" ms（门槛 ≤250 ms）　|　禁止工具误触发 ")
                .append((int) number(tool, "forbiddenViolationCases")).append(" 例</text>");
        svg.append("</svg>");
        return svg.toString();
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

    /**
     * 比例统一成 0~1：工具评测集返回百分数（如 100.0），事实一致性返回小数（如 1.0），
     * 两个模块口径不同，汇总前必须归一，否则会出现 10000% 这种明显失真。
     */
    private static double rate(Map<String, Object> source, String key) {
        double value = number(source, key);
        return value > 1.0 ? round(value / 100.0) : value;
    }

    private static double ratio(int part, int total) {
        return total == 0 ? 0 : round((double) part / total);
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
        return String.format(Locale.ROOT, "%.1f%%", value * 100);
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static String join(Object list) {
        if (!(list instanceof List<?> items) || items.isEmpty()) {
            return "—";
        }
        return String.join("、", items.stream().map(String::valueOf).toList());
    }
}