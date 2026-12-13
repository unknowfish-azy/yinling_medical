package com.example.ylysh.service.rag.sag2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * SAG2 自适应参数调优回归：按索引段落规模分档，关闭时退回固定配置。
 */
class Sag2AdaptiveTunerTest {

    private final Sag2Properties properties = new Sag2Properties();
    private final Sag2AdaptiveTuner tuner = new Sag2AdaptiveTuner(properties);

    @Test
    @DisplayName("关闭自适应时退回顶层固定配置，行为与升级前一致")
    void disabledFallsBackToTopLevel() {
        properties.getAdaptive().setEnabled(false);
        properties.setTopN(7);
        properties.setMaxRounds(5);

        Sag2AdaptiveTuner.Sag2Tuning tuning = tuner.tune(9999);

        assertEquals(7, tuning.topN());
        assertEquals(5, tuning.maxRounds());
        assertEquals("default", tuning.scale());
    }

    @Test
    @DisplayName("小规模库走 small 档：小配额低跳数")
    void smallScale() {
        Sag2AdaptiveTuner.Sag2Tuning tuning = tuner.tune(1);

        assertEquals(properties.getAdaptive().getSmallTopN(), tuning.topN());
        assertEquals(properties.getAdaptive().getSmallMaxRounds(), tuning.maxRounds());
        assertEquals("small", tuning.scale());
    }

    @Test
    @DisplayName("分档边界：small 上限仍属 small，超过即 medium")
    void smallBoundary() {
        int boundary = properties.getAdaptive().getSmallMaxChunks();

        assertEquals("small", tuner.tune(boundary).scale());
        assertEquals("medium", tuner.tune(boundary + 1).scale());
    }

    @Test
    @DisplayName("分档边界：medium 上限仍属 medium，超过即 large")
    void mediumBoundary() {
        int boundary = properties.getAdaptive().getMediumMaxChunks();

        assertEquals("medium", tuner.tune(boundary).scale());
        assertEquals("large", tuner.tune(boundary + 1).scale());
    }

    @Test
    @DisplayName("大规模库放宽召回与跳数，避免多跳走不到目标段落")
    void largeScaleRaisesQuota() {
        Sag2AdaptiveTuner.Sag2Tuning tuning = tuner.tune(100_000);

        assertEquals(properties.getAdaptive().getLargeTopN(), tuning.topN());
        assertEquals(properties.getAdaptive().getLargeMaxRounds(), tuning.maxRounds());
        assertEquals("large", tuning.scale());
    }
}
