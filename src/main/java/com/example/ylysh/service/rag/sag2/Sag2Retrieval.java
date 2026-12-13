package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.example.ylysh.service.rag.RagQueryPlanner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SAG2 多跳检索编排（P1-4）。
 * <p>
 * 一轮 = 「粗召回 → JEV 判定 → 扩词」：
 * </p>
 * <ol>
 *   <li>按索引规模自适应取 {@code topN / maxRounds}；</li>
 *   <li>用「问题 + 已扩词」做多片段混合召回（三元组 BM25 + 二元组补召回）；</li>
 *   <li>JEV 判定过滤无效候选，并抽取下一跳关键词；</li>
 *   <li>融合排序，轮次衰减压低后跳证据；</li>
 *   <li>命中任一停止条件即停：覆盖度达标 / 达到最大跳数 / 本轮无新增证据。</li>
 * </ol>
 * 输出 top-K 证据交给既有「校验 → 上下文 → 生成 → 溯源」链路，不改动原有编排。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Sag2Retrieval {

    private final Sag2Properties properties;
    private final Sag2IndexBuilder indexBuilder;
    private final Sag2Searcher searcher;
    private final Sag2JevJudge jevJudge;
    private final Sag2Ranker ranker;
    private final Sag2AdaptiveTuner tuner;
    private final CareKnowledgeService knowledge;

    /**
     * 执行一次 SAG2 多跳检索。
     *
     * @param question 用户原问题
     * @param plan     既有 {@link RagQueryPlanner} 规划结果（提供意图与查询变体）
     */
    public Sag2SearchResult retrieve(String question, RagQueryPlanner.Plan plan) {
        long start = System.currentTimeMillis();
        int chunkCount = indexBuilder.count();
        if (chunkCount == 0) {
            // 通道被手动指定为 sag2、但启动期未建库时兜底建一次，避免直接空手而归
            indexBuilder.ensureIndexed();
            chunkCount = indexBuilder.count();
        }
        Sag2AdaptiveTuner.Sag2Tuning tuning = tuner.tune(chunkCount);
        int topN = Math.max(1, tuning.topN());
        int maxRounds = Math.max(1, tuning.maxRounds());
        int topK = Math.max(1, properties.getTopK());
        double threshold = properties.getCoverageThreshold();

        KnowledgeLexicon lexicon = knowledge.lexiconSnapshot();
        String normalized = RagQueryPlanner.normalize(question);
        List<String> expanded = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Map<String, Sag2Ranker.Scored> best = new LinkedHashMap<>();
        boolean jevDegraded = false;
        int rounds = 0;
        int evidenceCount = 0;

        for (int round = 0; round < maxRounds; round++) {
            List<String> segments = buildSegments(question, plan, expanded, round);
            List<Sag2IndexStore.Sag2Hit> hits = searcher.searchSegments(segments, topN);
            if (hits.isEmpty()) {
                break;
            }
            double batchMax = hits.stream().mapToDouble(Sag2IndexStore.Sag2Hit::score).max().orElse(0.0);
            Sag2JevJudge.JudgeResult judged = jevJudge.judge(question, hits);
            jevDegraded = jevDegraded || judged.degraded();
            Map<String, Sag2JevJudge.Verdict> verdicts = judged.verdicts();

            int newEvidence = 0;
            for (Sag2IndexStore.Sag2Hit hit : hits) {
                Sag2JevJudge.Verdict verdict = verdicts.get(hit.chunkId());
                if (verdict == null || !verdict.evidence()) {
                    continue;
                }
                for (String keyword : verdict.keywords()) {
                    if (keyword != null && keyword.length() >= 2 && !normalized.contains(keyword)) {
                        expanded.add(keyword);
                    }
                }
                if (seen.add(hit.chunkId())) {
                    newEvidence++;
                    evidenceCount++;
                }
                Sag2Ranker.Scored scored = ranker.score(hit, round, batchMax, verdict, normalized, lexicon);
                Sag2Ranker.Scored prev = best.get(hit.chunkId());
                if (prev == null || scored.score() > prev.score()) {
                    best.put(hit.chunkId(), scored);
                }
            }
            rounds = round + 1;

            double coverage = Math.min(1.0, evidenceCount / (double) topK);
            if (coverage >= threshold) {
                break;
            }
            if (newEvidence == 0) {
                break;
            }
        }

        List<Sag2Evidence> evidences = best.values().stream()
                .sorted(Comparator.comparingDouble((Sag2Ranker.Scored scored) -> scored.score()).reversed())
                .limit(topK)
                .map(scored -> new Sag2Evidence(scored.hit(), scored.score(), scored.round(), scored.confidence()))
                .toList();
        log.debug("SAG2 多跳检索完成：rounds={} evidences={} chunks={} degraded={}",
                rounds, evidences.size(), chunkCount, jevDegraded);
        return new Sag2SearchResult(evidences, List.copyOf(expanded), rounds, jevDegraded,
                System.currentTimeMillis() - start, chunkCount, tuning.scale(), topN, maxRounds);
    }

    /**
     * 构造本轮检索片段：第 0 轮用规划器查询变体，之后追加已扩词。
     * 扩词过多时截断，避免查询片段失控。
     */
    private List<String> buildSegments(String question, RagQueryPlanner.Plan plan, List<String> expanded, int round) {
        List<String> segments = new ArrayList<>();
        if (plan != null && plan.queries() != null) {
            for (String query : plan.queries()) {
                addSegment(segments, query);
            }
        } else {
            addSegment(segments, question);
        }
        if (round == 0) {
            // 词法降级时没有模型扩词，用内置口语映射补召回（如「噎着」→「噎食」）
            for (String synonym : Sag2LexicalQuery.synonyms(question)) {
                addSegment(segments, synonym);
            }
        }
        if (round > 0) {
            int limit = Math.min(expanded.size(), MAX_EXPANSION_SEGMENTS);
            for (int i = 0; i < limit; i++) {
                addSegment(segments, expanded.get(i));
            }
        }
        return segments;
    }

    private static void addSegment(List<String> segments, String segment) {
        if (segment == null || segment.isBlank() || segments.contains(segment)) {
            return;
        }
        segments.add(segment);
    }

    /** 单轮最多追加的扩词片段数 */
    private static final int MAX_EXPANSION_SEGMENTS = 8;

    /**
     * 单条 SAG2 证据。
     *
     * @param hit        索引命中（含 chunk_id / 标题 / 正文）
     * @param score      融合分数
     * @param round      命中轮次
     * @param confidence JEV 置信度
     */
    public record Sag2Evidence(Sag2IndexStore.Sag2Hit hit, double score, int round, double confidence) {
    }

    /**
     * 一次多跳检索的结果。
     *
     * @param evidences        排序后的 top-K 证据
     * @param expandedKeywords 检索过程中累计的扩词
     * @param rounds            实际跳数
     * @param jevDegraded      是否发生过 JEV 降级
     * @param latencyMs         检索耗时
     * @param chunkCount        建库时索引段落数
     * @param scale             自适应命中的规模档
     * @param topN              本轮粗召回条数
     * @param maxRounds         允许的最大跳数
     */
    public record Sag2SearchResult(List<Sag2Evidence> evidences, List<String> expandedKeywords,
                                   int rounds, boolean jevDegraded, double latencyMs,
                                   int chunkCount, String scale, int topN, int maxRounds) {
    }
}
