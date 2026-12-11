package com.example.ylysh.service.rag;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 三种检索策略的开关对比评测：Multi-Query、Parent Document Retriever、HyDE。
 * <p>
 * 与 {@code BaselineEvaluationTest} 的分工：基线评测固化「单路关键词检索」的口径，
 * 本类固化「策略开与关的差值」，两者共用同一份标注集 {@code evaluation/retrieval-golden-set.json}。
 * <p>
 * 全部离线、不启动 Spring、不连库、不调大模型，因此断网可跑、结果可复现：
 * <ul>
 *   <li>Multi-Query：用真实规划器（规则分支）产出的改写词各跑一路，按 RRF 融合后与单路对比；</li>
 *   <li>PDR：用<b>伪语义向量</b>（字符二元组哈希）分别建「整条索引」与「子块索引」，比较召回与命中字段分布；</li>
 *   <li>HyDE：真实质量依赖模型生成，离线只测「触发率」与「假设答案质量足够时的召回上界」。</li>
 * </ul>
 * 伪语义向量只模拟字面重叠，真实嵌入模型的相关性更强；它能回答的是「切块粒度改变后召回怎么变」，
 * 不能替代线上 A/B。
 * <p>
 * 产物写到 {@code docs/evaluation/strategy-comparison.md}。
 */
class RagStrategyEvaluationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String GOLDEN_RESOURCE = "evaluation/retrieval-golden-set.json";
    private static final Path OUTPUT = Path.of("docs", "evaluation", "strategy-comparison.md");
    private static final int TOP_K = 5;
    private static final int DIM = 256;
    private static final double MULTI_QUERY_WEIGHT = 0.6;
    private static final int MAX_EXPANSIONS = 2;
    private static final int HYDE_TRIGGER_HITS = 2;

    /** 标注样本 */
    private record Case(String id, String category, boolean core, String query, List<String> expected) {
    }

    /** 一组策略下的指标 */
    private record Metrics(double hitAt1, double hitAt3, double hitAt5, double mrr,
                           double p50Ms, double p95Ms) {
    }

    @Test
    @DisplayName("策略对比评测：Multi-Query / PDR / HyDE 的开关差值，输出 Markdown")
    void compareStrategies() throws Exception {
        List<Case> cases = loadGolden();
        assertTrue(cases.size() >= 30, "标注集过小，策略对比没有代表性：" + cases.size());

        CareKnowledgeService knowledge = newKnowledgeService();
        RagQueryPlanner planner = new RagQueryPlanner(mock(LlmClientService.class), knowledge, false);

        // ---- Multi-Query：单路 vs 改写词扩展 + RRF ----
        Metrics single = evaluate(cases, query -> titles(knowledge.search(
                query, TOP_K, "eval", null, null, null, false)));
        Metrics multi = evaluate(cases, query -> multiQueryTitles(knowledge, planner, query));

        // ---- PDR：整条索引 vs 子块索引（伪语义向量） ----
        List<KnowledgeChunk> parents = knowledge.library();
        List<RagChildChunk> children = knowledge.childChunks();
        Map<String, KnowledgeChunk> parentMap = new LinkedHashMap<>();
        for (KnowledgeChunk parent : parents) {
            parentMap.put(parent.key(), parent);
        }
        KnowledgeVectorStore whole = new KnowledgeVectorStore(null, null, MAPPER, null);
        whole.seed(parents, parents.stream().map(chunk -> fakeEmbed(chunk.text())).toList());
        KnowledgeVectorStore split = new KnowledgeVectorStore(null, null, MAPPER, null);
        split.seedChildren(children, children.stream().map(child -> fakeEmbed(child.text())).toList(),
                parentMap);

        Metrics wholeMetrics = evaluate(cases, query -> storeTitles(whole, query));
        Metrics splitMetrics = evaluate(cases, query -> storeTitles(split, query));
        Map<String, Integer> fieldHits = fieldDistribution(split, cases);
        Map<String, Integer> fieldTotals = childFieldTotals(children);

        // ---- HyDE：触发率与召回上界 ----
        int triggered = 0;
        int recovered = 0;
        for (Case item : cases) {
            List<String> primary = titles(knowledge.search(item.query, TOP_K, "eval", null, null, null, false));
            if (primary.size() >= HYDE_TRIGGER_HITS) {
                continue;
            }
            triggered++;
            // 理想假设答案：用期望条目的正文当"模型写出来的假设答案"，测的是上界而不是真实效果
            String hypothetical = hypotheticalOf(knowledge, item);
            if (hypothetical.isEmpty()) {
                continue;
            }
            List<String> supplement = storeTitles(split, hypothetical);
            if (supplement.stream().anyMatch(item.expected()::contains)) {
                recovered++;
            }
        }
        double triggerRate = triggered / (double) cases.size();
        double upperBound = triggered == 0 ? 0 : recovered / (double) triggered;

        // ---- 门禁：策略只能持平或更好，不允许劣化 ----
        assertTrue(multi.hitAt5() >= single.hitAt5() - 0.02,
                "Multi-Query 让 hit@5 从 " + pct(single.hitAt5()) + " 掉到 " + pct(multi.hitAt5()));
        assertTrue(splitMetrics.hitAt5() >= wholeMetrics.hitAt5() - 0.02,
                "子块索引让 hit@5 从 " + pct(wholeMetrics.hitAt5()) + " 掉到 " + pct(splitMetrics.hitAt5()));
        assertTrue(fieldTotals.getOrDefault(RagChildChunk.FIELD_QUESTION, 0) > 0,
                "问法子块没有生成，PDR 的主要增益来源缺失");

        System.out.printf("[STRATEGY] multi-query hit@5 %.3f -> %.3f, mrr %.3f -> %.3f%n",
                single.hitAt5(), multi.hitAt5(), single.mrr(), multi.mrr());
        System.out.printf("[STRATEGY] pdr hit@5 %.3f -> %.3f, mrr %.3f -> %.3f, children=%d%n",
                wholeMetrics.hitAt5(), splitMetrics.hitAt5(), wholeMetrics.mrr(), splitMetrics.mrr(),
                children.size());
        System.out.printf("[STRATEGY] hyde triggerRate=%.3f upperBound=%.3f%n", triggerRate, upperBound);

        writeReport(cases, single, multi, wholeMetrics, splitMetrics, fieldHits, fieldTotals,
                parents.size(), children.size(), triggerRate, upperBound, triggered, recovered);
    }

    // ---------------- Multi-Query ----------------

    private List<String> multiQueryTitles(CareKnowledgeService knowledge, RagQueryPlanner planner, String query) {
        List<Map<String, Object>> primary = knowledge.search(query, TOP_K, "eval", null, null, null, false);
        List<RagFusion.Route> routes = new ArrayList<>();
        routes.add(new RagFusion.Route("primary", 1.0, primary));
        int added = 0;
        for (String candidate : planner.plan(query).queries()) {
            String clean = candidate == null ? "" : candidate.trim();
            if (clean.isEmpty() || added >= MAX_EXPANSIONS
                    || RagQueryPlanner.normalize(clean).equals(RagQueryPlanner.normalize(query))) {
                continue;
            }
            routes.add(new RagFusion.Route(clean, MULTI_QUERY_WEIGHT,
                    knowledge.search(clean, TOP_K, "eval", null, null, null, false)));
            added++;
        }
        return routes.size() == 1 ? titles(primary) : titles(RagFusion.fuse(routes, TOP_K));
    }

    // ---------------- PDR ----------------

    private List<String> storeTitles(KnowledgeVectorStore store, String query) {
        List<String> titles = new ArrayList<>();
        for (KnowledgeVectorStore.RetrievedChunk hit : store.searchDetailed(fakeEmbed(query), TOP_K)) {
            if (!titles.contains(hit.chunk().title())) {
                titles.add(hit.chunk().title());
            }
        }
        return titles;
    }

    /** 命中字段分布：复盘召回到底靠标题、正文还是常见问法 */
    private Map<String, Integer> fieldDistribution(KnowledgeVectorStore store, List<Case> cases) {
        Map<String, Integer> distribution = new LinkedHashMap<>();
        for (Case item : cases) {
            for (KnowledgeVectorStore.RetrievedChunk hit : store.searchDetailed(fakeEmbed(item.query()), TOP_K)) {
                distribution.merge(hit.field(), 1, Integer::sum);
            }
        }
        return distribution;
    }

    private Map<String, Integer> childFieldTotals(List<RagChildChunk> children) {
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (RagChildChunk child : children) {
            totals.merge(child.field(), 1, Integer::sum);
        }
        return totals;
    }

    // ---------------- HyDE ----------------

    private String hypotheticalOf(CareKnowledgeService knowledge, Case item) {
        for (String expected : item.expected()) {
            for (KnowledgeChunk parent : knowledge.library()) {
                if (parent.title().equals(expected)) {
                    return parent.title() + "。" + parent.content();
                }
            }
        }
        return "";
    }

    // ---------------- 指标 ----------------

    private Metrics evaluate(List<Case> cases, Function<String, List<String>> retriever) {
        int hit1 = 0;
        int hit3 = 0;
        int hit5 = 0;
        double mrr = 0;
        List<Double> latency = new ArrayList<>();
        for (Case item : cases) {
            long started = System.nanoTime();
            List<String> titles = retriever.apply(item.query());
            latency.add((System.nanoTime() - started) / 1_000_000.0);
            int rank = firstRank(titles, item.expected());
            if (rank == 1) {
                hit1++;
            }
            if (rank >= 1 && rank <= 3) {
                hit3++;
            }
            if (rank >= 1 && rank <= 5) {
                hit5++;
            }
            mrr += rank == 0 ? 0 : 1.0 / rank;
        }
        int total = cases.size();
        return new Metrics(hit1 / (double) total, hit3 / (double) total, hit5 / (double) total,
                mrr / total, percentile(latency, 0.50), percentile(latency, 0.95));
    }

    private static int firstRank(List<String> titles, List<String> expected) {
        for (int i = 0; i < titles.size(); i++) {
            if (expected.contains(titles.get(i))) {
                return i + 1;
            }
        }
        return 0;
    }

    private static List<String> titles(List<Map<String, Object>> hits) {
        List<String> titles = new ArrayList<>();
        for (Map<String, Object> hit : hits) {
            titles.add(String.valueOf(hit.get("title")));
        }
        return titles;
    }

    private static double percentile(List<Double> values, double quantile) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        int index = Math.min(sorted.size() - 1, (int) Math.ceil(quantile * sorted.size()) - 1);
        return sorted.get(Math.max(0, index));
    }

    // ---------------- 数据与向量 ----------------

    private CareKnowledgeService newKnowledgeService() {
        // embedding 显式不可用：保证关键词侧结论不被向量路干扰
        LlmClientService llm = mock(LlmClientService.class);
        return new CareKnowledgeService(llm, null, null);
    }

    private List<Case> loadGolden() throws Exception {
        try (InputStream in = RagStrategyEvaluationTest.class.getClassLoader()
                .getResourceAsStream(GOLDEN_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("检索标注集不存在：" + GOLDEN_RESOURCE);
            }
            JsonNode root = MAPPER.readTree(in);
            List<Case> cases = new ArrayList<>();
            for (JsonNode node : root.path("cases")) {
                List<String> expected = new ArrayList<>();
                node.path("expected").forEach(item -> expected.add(item.asText()));
                boolean core = !node.hasNonNull("core") || node.get("core").asBoolean(true);
                cases.add(new Case(node.path("id").asText(), node.path("category").asText(), core,
                        node.path("query").asText(), List.copyOf(expected)));
            }
            return cases;
        }
    }

    /**
     * 伪语义向量：字符二元组 + 单字哈希到固定维度并归一化。
     * <p>
     * 离线可复现、无模型依赖；模拟的是"字面重叠"的语义强度，足以比较切块粒度带来的差异，
     * 但不能代表真实嵌入模型的召回上限。
     */
    private static double[] fakeEmbed(String text) {
        double[] vector = new double[DIM];
        String normalized = text == null ? "" : text.replaceAll("\\s+", "");
        for (int i = 0; i + 1 < normalized.length(); i++) {
            vector[Math.floorMod(normalized.substring(i, i + 2).hashCode(), DIM)] += 1.0;
        }
        for (int i = 0; i < normalized.length(); i++) {
            vector[Math.floorMod(normalized.charAt(i), DIM)] += 0.5;
        }
        double norm = 0;
        for (double value : vector) {
            norm += value * value;
        }
        norm = Math.sqrt(norm);
        if (norm == 0) {
            return vector;
        }
        for (int i = 0; i < DIM; i++) {
            vector[i] /= norm;
        }
        return vector;
    }

    // ---------------- 报告 ----------------

    private void writeReport(List<Case> cases, Metrics single, Metrics multi,
                             Metrics wholeMetrics, Metrics splitMetrics,
                             Map<String, Integer> fieldHits, Map<String, Integer> fieldTotals,
                             int parentCount, int childCount, double triggerRate, double upperBound,
                             int triggered, int recovered) throws Exception {
        StringBuilder md = new StringBuilder();
        md.append("# 检索策略开关对比\n\n");
        md.append("- 生成时间：").append(LocalDateTime.now().format(TS)).append('\n');
        md.append("- 标注集：").append(GOLDEN_RESOURCE).append("（").append(cases.size())
                .append(" 条，命中 expected 任一标题即算相关）\n");
        md.append("- 口径：离线、不调大模型、不连库；向量侧使用伪语义向量（字符二元组哈希），")
                .append("只用于比较切块粒度，不代表真实嵌入模型的召回上限\n\n");

        md.append("## Multi-Query（改写词扩展 + RRF 融合）\n\n");
        md.append("| 方案 | hit@1 | hit@3 | hit@5 | MRR | P50 | P95 |\n");
        md.append("| --- | --- | --- | --- | --- | --- | --- |\n");
        md.append(row("单路检索", single)).append(row("改写词扩展 + RRF", multi)).append('\n');
        md.append("改写词由真实规划器的规则分支产出，最多 ").append(MAX_EXPANSIONS)
                .append(" 条，扩展路权重 ").append(MULTI_QUERY_WEIGHT).append("；扩展路不写缺口日志。\n\n");

        md.append("## Parent Document Retriever（子块索引）\n\n");
        md.append("| 方案 | hit@1 | hit@3 | hit@5 | MRR | P50 | P95 |\n");
        md.append("| --- | --- | --- | --- | --- | --- | --- |\n");
        md.append(row("整条索引（" + parentCount + " 条）", wholeMetrics))
                .append(row("子块索引（" + childCount + " 条）", splitMetrics)).append('\n');
        md.append("命中字段分布（子块索引，Top").append(TOP_K).append("）：\n\n");
        md.append("| 字段 | 子块数 | 命中次数 | 命中占比 |\n");
        md.append("| --- | --- | --- | --- |\n");
        int hitTotal = fieldHits.values().stream().mapToInt(Integer::intValue).sum();
        for (Map.Entry<String, Integer> entry : fieldTotals.entrySet()) {
            int hits = fieldHits.getOrDefault(entry.getKey(), 0);
            md.append("| ").append(entry.getKey()).append(" | ").append(entry.getValue())
                    .append(" | ").append(hits).append(" | ")
                    .append(hitTotal == 0 ? "0.0%" : pct(hits / (double) hitTotal)).append(" |\n");
        }
        md.append('\n');

        md.append("## HyDE（命中不足时补一路语义召回）\n\n");
        md.append("- 触发率（主路命中 < ").append(HYDE_TRIGGER_HITS).append("）：")
                .append(pct(triggerRate)).append("（").append(triggered).append("/")
                .append(cases.size()).append("）\n");
        md.append("- 召回上界（假设答案用期望条目正文模拟）：").append(pct(upperBound))
                .append("（").append(recovered).append("/").append(triggered).append("）\n");
        md.append("- 真实效果依赖模型生成的假设答案质量，需线上 A/B 才能定论；离线只给出触发面与上界。\n\n");

        md.append("## 结论口径\n\n");
        md.append("- 策略只能持平或更好：Multi-Query 与 PDR 的 hit@5 相对关闭时下降超过 2pp 即判定失败。\n");
        md.append("- 每次调整 `care.rag.pdr.*`、`care.rag.multi-query.*`、`care.rag.hyde.*` 或知识库内容后重跑本评测。\n");

        Files.createDirectories(OUTPUT.getParent());
        Files.writeString(OUTPUT, md.toString(), StandardCharsets.UTF_8);
        System.out.println("[STRATEGY] 报告：" + OUTPUT.toAbsolutePath());
    }

    private static String row(String name, Metrics metrics) {
        return "| " + name + " | " + pct(metrics.hitAt1()) + " | " + pct(metrics.hitAt3())
                + " | " + pct(metrics.hitAt5()) + " | " + String.format("%.3f", metrics.mrr())
                + " | " + String.format("%.2f", metrics.p50Ms()) + "ms | "
                + String.format("%.2f", metrics.p95Ms()) + "ms |\n";
    }

    private static String pct(double value) {
        return String.format("%.1f%%", value * 100);
    }
}
