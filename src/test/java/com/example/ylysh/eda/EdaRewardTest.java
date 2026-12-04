package com.example.ylysh.eda;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 奖励与校验的口径必须可复算：不给主观分留位置。
 */
class EdaRewardTest {

    @Test
    @DisplayName("全成功且无风险时等于权重前三项之和")
    void perfectRun() {
        double reward = EdaReward.compute(true, 1.0, 1.0, 0.0, 0, 0);
        assertEquals(0.75, reward, 1e-9);
    }

    @Test
    @DisplayName("失败仍有证据时只保留证据与校验分")
    void failedRun() {
        double reward = EdaReward.compute(false, 1.0, 1.0, 0.0, 0, 0);
        assertEquals(0.35, reward, 1e-9);
    }

    @Test
    @DisplayName("风险与成本同时惩罚，结果裁剪到 [0,1]")
    void penaltyClamped() {
        double reward = EdaReward.compute(true, 0, 0, 1.0, 5, 1.0);
        // 0.40 成功 - 0.15 风险 - 0.05 人工介入 - 0.05 成本 = 0.15
        assertEquals(0.15, reward, 1e-9);
        assertEquals(0, EdaReward.compute(false, 0, 0, 1.0, 10, 1.0), 1e-9);
    }

    @Test
    @DisplayName("权重版本号变化说明口径变了，不能与旧指标直接比较")
    void weightVersion() {
        assertEquals("w-0.40-0.15-0.20-0.15-0.05-0.05", EdaReward.DEFAULT.version());
        EdaReward.Weights tuned = new EdaReward.Weights(0.5, 0.1, 0.2, 0.1, 0.05, 0.05);
        assertTrue(!tuned.version().equals(EdaReward.DEFAULT.version()));
    }

    @Test
    @DisplayName("校验口径：证据率、通过率、高风险占比都是整数比")
    void verifier() {
        EdaResultVerifier.Verdict verdict = EdaResultVerifier.evaluate(4, 3, 2, 1);
        assertEquals(0.5, verdict.evidence(), 1e-9);
        assertEquals(0.75, verdict.verifyPass(), 1e-9);
        assertEquals(0.25, verdict.riskPenalty(), 1e-9);

        EdaResultVerifier.Verdict empty = EdaResultVerifier.evaluate(0, 0, 0, 0);
        assertEquals(0, empty.evidence());
        assertEquals(0, empty.verifyPass());
    }
}
