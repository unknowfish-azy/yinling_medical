package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * SAG2 动态权重排序（P1-2）。
 * <p>
 * 把三路信号融合成单条证据的分数：
 * </p>
 * <pre>
 * score = ( 归一化BM25 × bm25Weight
 *         + JEV置信度 × jevWeight
 *         + 词表命中度 × lexiconWeight ) × roundDecay ^ round
 * </pre>
 * <p>
 * 归一化 BM25 用「本轮最大 BM25」做分母，消除不同查询间分数量纲差异；
 * 轮次衰减保证先跳命中的证据优先，避免后续扩词把更相关的段落挤下去。
 * </p>
 */
@Component
@RequiredArgsConstructor
public class Sag2Ranker {

    private final Sag2Properties properties;

    /** 计算单条命中的融合分数 */
    public Scored score(Sag2IndexStore.Sag2Hit hit, int round, double batchMaxBm25,
                        Sag2JevJudge.Verdict verdict, String normalizedQuery, KnowledgeLexicon lexicon) {
        double bm25 = normalizeBm25(hit.score(), batchMaxBm25);
        double jev = verdict != null && verdict.evidence() ? clamp01(verdict.confidence()) : 0.0;
        double lexiconScore = lexiconScore(hit, normalizedQuery, lexicon);
        double decay = Math.pow(Math.max(0.0, properties.getRank().getRoundDecay()), Math.max(0, round));
        double fused = (bm25 * properties.getRank().getBm25Weight()
                + jev * properties.getRank().getJevWeight()
                + lexiconScore * properties.getRank().getLexiconWeight()) * decay;
        double confidence = verdict == null ? 0.0 : clamp01(verdict.confidence());
        return new Scored(hit, round, fused, bm25, jev, lexiconScore, confidence);
    }

    /** 词表命中度：标题命中权重高于正文，避免正文顺带提及时压过主题相同的段落 */
    private double lexiconScore(Sag2IndexStore.Sag2Hit hit, String query, KnowledgeLexicon lexicon) {
        if (lexicon == null || query == null || query.isBlank()) {
            return 0.0;
        }
        Set<String> queryTerms = new LinkedHashSet<>();
        for (String word : lexicon.keywordUniverse()) {
            if (word.length() >= 2 && query.contains(word)) {
                queryTerms.add(word);
            }
        }
        if (queryTerms.isEmpty()) {
            return 0.0;
        }
        String title = hit.title() == null ? "" : hit.title();
        String content = hit.content() == null ? "" : hit.content();
        double matched = 0;
        for (String term : queryTerms) {
            if (title.contains(term)) {
                matched += 1.0;
            } else if (content.contains(term)) {
                matched += CONTENT_TERM_WEIGHT;
            }
        }
        return clamp01(matched / queryTerms.size());
    }

    /** 正文命中相对标题命中的折扣：标题是主题标签，正文可能只是顺带提到 */
    private static final double CONTENT_TERM_WEIGHT = 0.4;

    /** BM25 归一化到 0~1；本轮全部为 0 时按 0 处理，避免除零 */
    private static double normalizeBm25(double score, double batchMax) {
        if (batchMax > 0) {
            return clamp01(score / batchMax);
        }
        return score > 0 ? 1.0 : 0.0;
    }

    private static double clamp01(double value) {
        if (value < 0.0) {
            return 0.0;
        }
        return Math.min(1.0, value);
    }

    /**
     * 单条命中的排序结果。
     *
     * @param hit          索引命中
     * @param round        命中轮次（0 起）
     * @param score        融合分数（越大越相关）
     * @param bm25Score    归一化 BM25 分量
     * @param jevScore     JEV 置信度分量
     * @param lexiconScore 词表命中度分量
     * @param confidence    JEV 原始置信度，用于结果展示
     */
    public record Scored(Sag2IndexStore.Sag2Hit hit, int round, double score, double bm25Score,
                         double jevScore, double lexiconScore, double confidence) {
    }
}
