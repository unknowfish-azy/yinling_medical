package com.example.ylysh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 药名比对纯函数测试：钉住"同成分不同写法"与"不同药"的分界。
 */
class OcrTextMatcherTest {

    @Test
    @DisplayName("通用名逐字一致时相似度为 1")
    void shouldMatchExactName() {
        double score = OcrTextMatcher.similarity(
                OcrTextMatcher.core("阿司匹林肠溶片"), "拜阿司匹灵 阿司匹林肠溶片 100mg");
        assertEquals(1.0, score);
    }

    @Test
    @DisplayName("剂型后缀（含肠溶片）不参与比对，只剩通用名后应判一致")
    void shouldMatchAfterStrippingForm() {
        assertEquals("阿司匹林", OcrTextMatcher.core("阿司匹林肠溶片"));
        double score = OcrTextMatcher.similarity(
                OcrTextMatcher.core("阿司匹林肠溶片"), "阿司匹林 100mg");
        assertTrue(score >= 0.9, "去掉剂型后应高度相似，实际 " + score);
    }

    @Test
    @DisplayName("商品名靠词典归一到同成分，得分 0.95")
    void shouldResolveBrandAlias() {
        double score = OcrTextMatcher.aliasAwareScore("阿司匹林肠溶片", "拜阿司匹灵 100mg");
        assertTrue(score >= 0.95, "拜阿司匹灵应识别为阿司匹林，实际 " + score);
    }

    @Test
    @DisplayName("不同药即使共享后缀也不能判一致")
    void shouldNotMatchDifferentDrugs() {
        double score = OcrTextMatcher.bestScore("美托洛尔片", List.of("比索洛尔片 5mg"));
        assertTrue(score < OcrTextMatcher.DEFAULT_MATCH_THRESHOLD,
                "美托洛尔与比索洛尔是两种药，得分应低于一致阈值，实际 " + score);
        // 共享"洛尔"后缀会拿到一点相似度，但不足以进入"需复核"区间，直接判不一致
        assertEquals(OcrTextMatcher.MISMATCH,
                OcrTextMatcher.decide(score, OcrTextMatcher.DEFAULT_MATCH_THRESHOLD,
                        OcrTextMatcher.DEFAULT_REVIEW_THRESHOLD));
    }

    @Test
    @DisplayName("只有英文与数字时判为未识别，而不是判吃错药")
    void shouldTreatLatinOnlyAsUnreadable() {
        List<String> lines = List.of("100mg 12s", "Bayer AG");
        assertFalse(OcrTextMatcher.readable(lines));
    }

    @Test
    @DisplayName("阈值边界：等于阈值即判一致")
    void shouldUseInclusiveThreshold() {
        assertEquals(OcrTextMatcher.MATCHED, OcrTextMatcher.decide(0.62, 0.62, 0.38));
        assertEquals(OcrTextMatcher.UNCERTAIN, OcrTextMatcher.decide(0.38, 0.62, 0.38));
        assertEquals(OcrTextMatcher.MISMATCH, OcrTextMatcher.decide(0.379, 0.62, 0.38));
    }

    @Test
    @DisplayName("空行与 null 不抛异常")
    void shouldHandleBlankInput() {
        assertEquals(0, OcrTextMatcher.bestScore(null, null), 1e-9);
        assertEquals(0, OcrTextMatcher.hanCount(null));
        assertEquals("", OcrTextMatcher.bestLine("阿司匹林片", List.of()));
    }
}
