package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SAG2 动态权重排序回归：BM25 归一化、JEV 置信度、词表命中度与轮次衰减。
 */
class Sag2RankerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Sag2Properties properties = new Sag2Properties();
    private final Sag2Ranker ranker = new Sag2Ranker(properties);

    private static Sag2IndexStore.Sag2Hit hit(String title, String content, double score) {
        return new Sag2IndexStore.Sag2Hit("k1", title, content, "k1", "care-knowledge", score);
    }

    private static Sag2JevJudge.Verdict evidence(double confidence) {
        return new Sag2JevJudge.Verdict(true, confidence, List.of(), "ok");
    }

    @Test
    @DisplayName("融合分数 = 归一化BM25×权重 + JEV置信度×权重 + 词表×权重")
    void fusedScore() {
        properties.getRank().setBm25Weight(1.0);
        properties.getRank().setJevWeight(0.6);
        properties.getRank().setLexiconWeight(0.3);

        Sag2Ranker.Scored scored = ranker.score(hit("尿管固定方法", "保持低于膀胱水平", 0.8),
                0, 1.0, evidence(0.9), "尿管怎么固定", null);

        assertEquals(0.8, scored.bm25Score(), 0.0001);
        assertEquals(0.9, scored.jevScore(), 0.0001);
        assertEquals(0.0, scored.lexiconScore(), 0.0001);
        assertEquals(0.8 + 0.9 * 0.6, scored.score(), 0.0001);
        assertEquals(0.9, scored.confidence(), 0.0001);
    }

    @Test
    @DisplayName("JEV 判为非证据时不贡献置信度分量")
    void nonEvidenceHasNoJevComponent() {
        Sag2JevJudge.Verdict rejected = new Sag2JevJudge.Verdict(false, 0.95, List.of(), "无关");

        Sag2Ranker.Scored scored = ranker.score(hit("尿管固定方法", "内容", 0.5),
                0, 1.0, rejected, "尿管怎么固定", null);

        assertEquals(0.0, scored.jevScore(), 0.0001);
        assertEquals(0.5, scored.score(), 0.0001);
    }

    @Test
    @DisplayName("轮次衰减：后跳命中的同分证据排在先跳之后")
    void roundDecay() {
        properties.getRank().setJevWeight(0.0);
        properties.getRank().setLexiconWeight(0.0);
        properties.getRank().setRoundDecay(0.8);

        double round0 = ranker.score(hit("t", "c", 0.6), 0, 1.0, null, "q", null).score();
        double round1 = ranker.score(hit("t", "c", 0.6), 1, 1.0, null, "q", null).score();

        assertEquals(round0 * 0.8, round1, 0.0001);
    }

    @Test
    @DisplayName("本轮最大 BM25 为 0 时按 0 处理，避免除零")
    void zeroBatchMaxDoesNotDivideByZero() {
        Sag2Ranker.Scored scored = ranker.score(hit("t", "c", 0.0), 0, 0.0, null, "q", null);

        assertEquals(0.0, scored.bm25Score(), 0.0001);
        assertEquals(0.0, scored.score(), 0.0001);
    }

    @Test
    @DisplayName("词表命中度：问题命中的词表词出现在段落里才计分")
    void lexiconScore() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree(
                "{\"concepts\":[{\"term\":\"压疮\",\"aliases\":[\"褥疮\"],\"related\":[],\"category\":\"皮肤\"}]}"));

        Sag2Ranker.Scored hit = ranker.score(hit("压疮的预防", "每两小时翻身", 0.4),
                0, 1.0, null, "压疮怎么预防", lexicon);
        Sag2Ranker.Scored miss = ranker.score(hit("尿管固定", "保持低于膀胱", 0.4),
                0, 1.0, null, "压疮怎么预防", lexicon);

        assertTrue(hit.lexiconScore() > 0, "段落含词表词应计分");
        assertEquals(0.0, miss.lexiconScore(), 0.0001);
    }
}
