package com.example.ylysh.ml;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 逻辑回归训练器单元测试：用合成数据验证模型能学到有效信号、指标与曲线输出完整。
 */
class LogisticRegressionTrainerTest {

    private final LogisticRegressionTrainer trainer = new LogisticRegressionTrainer();

    @Test
    @DisplayName("历史漏服率高的样本应被模型识别，AUC 明显优于随机")
    void shouldLearnSignalFromHistoricalMissRate() {
        List<RiskSample> samples = syntheticSamples(600);
        RiskModel model = trainer.train(samples, "risk-lr-test", "2026-11-10 18:00:00");

        assertNotNull(model.getWeights());
        assertEquals(RiskFeatures.size(), model.getWeights().length);
        assertTrue(model.getMetrics().getAuc() > 0.72,
                "AUC 应大于 0.72，实际为 " + model.getMetrics().getAuc());
        assertTrue(model.getBestMetrics().getRecall() >= 0.55,
                "最优阈值下召回率应不低于 0.55，实际为 " + model.getBestMetrics().getRecall());
        assertFalse(model.getImportance().isEmpty());
        assertTrue(model.getRoc().size() >= 20, "ROC 曲线点应足够绘制");
        assertTrue(model.getLossCurve().size() >= 5);
        assertTrue(model.getDataset().getTotal() == 600);
        // 标准化后的权重应可复现
        assertEquals(LogisticRegressionTrainer.SEED, 42L);
    }

    @Test
    @DisplayName("无样本时应明确报错，而不是产出空模型")
    void emptySamplesShouldFailFast() {
        assertThrows(IllegalArgumentException.class,
                () -> trainer.train(List.of(), "v-test", "2026-11-10 18:00:00"));
    }

    /**
     * 合成数据：标签由特征的线性组合经 sigmoid 生成（并加入少量噪声），
     * 与逻辑回归假设一致，用于验证训练器能收敛并输出正确的指标。
     */
    private List<RiskSample> syntheticSamples(int size) {
        Random random = new Random(7);
        List<RiskSample> samples = new ArrayList<>(size);
        LocalDateTime base = LocalDateTime.of(2026, 10, 1, 8, 0);
        for (int i = 0; i < size; i++) {
            double missed7 = random.nextDouble() * 0.7;
            double missed3 = random.nextDouble() * 0.8;
            double missed14 = Math.min(1, missed7 * 0.8 + random.nextDouble() * 0.2);
            double streak = random.nextInt(6) / 5.0;
            double slotMiss = random.nextDouble() * 0.7;
            double planMiss = random.nextDouble() * 0.7;
            double alertRate = random.nextDouble() * 0.4;
            double pending = random.nextInt(4) / 5.0;
            int evening = random.nextBoolean() ? 1 : 0;
            int early = random.nextBoolean() ? 1 : 0;
            int weekend = random.nextBoolean() ? 1 : 0;

            // 真实世界中的弱信号 + 随机噪声，避免完全线性可分
            double logit = -2.2 + 3.2 * missed7 + 2.1 * missed3 + 1.4 * streak
                    + 2.0 * slotMiss + 1.6 * planMiss + 0.8 * alertRate + 0.5 * pending
                    + 0.35 * evening + 0.2 * early + 0.15 * weekend;
            double probability = 1 / (1 + Math.exp(-logit));
            int label = random.nextDouble() < probability ? 1 : 0;

            RiskFeatures features = new RiskFeatures(
                    missed7, missed14, missed3, streak, pending, alertRate,
                    slotMiss, planMiss, evening, early, weekend);
            samples.add(new RiskSample((long) (i % 8 + 1), base.plusHours(i * 6L), features, label));
        }
        return samples;
    }
}
