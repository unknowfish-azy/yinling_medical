package com.example.ylysh.depth;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 不确定性量化的边界：无证据、小样本、区间跨阈值、校准误差过大。
 */
class UncertaintyQuantifierTest {

    @Test
    void wilsonShouldStayInsideUnitInterval() {
        UncertaintyQuantifier.Interval none = UncertaintyQuantifier.wilson(0, 0, 1.96);
        assertEquals(0, none.lower());
        assertEquals(1, none.upper());

        UncertaintyQuantifier.Interval half = UncertaintyQuantifier.wilson(5, 10, 1.96);
        assertTrue(half.lower() > 0.23 && half.lower() < 0.24, "下界应约 0.237，实际 " + half.lower());
        assertTrue(half.upper() > 0.76 && half.upper() < 0.77, "上界应约 0.763，实际 " + half.upper());

        // 全失败时不能算出负下界
        assertEquals(0, UncertaintyQuantifier.wilson(0, 10, 1.96).lower(), 1e-9);
        // 全成功时不能超过 1
        assertEquals(1, UncertaintyQuantifier.wilson(10, 10, 1.96).upper(), 1e-9);
    }

    @Test
    void conformalQuantileShouldRefuseWhenSampleTooSmall() {
        List<Double> scores = List.of(0.1, 0.2, 0.3, 0.4, 0.5);
        assertEquals(0.5, UncertaintyQuantifier.conformalQuantile(scores, 0.2), 1e-9);
        // n=2、alpha=0.1 需要第 3 小，样本不够，必须返回无穷表示无保证
        assertTrue(Double.isInfinite(UncertaintyQuantifier.conformalQuantile(List.of(0.1, 0.2), 0.1)));
        assertTrue(Double.isInfinite(UncertaintyQuantifier.conformalQuantile(List.of(), 0.1)));
    }

    @Test
    void noEvidenceShouldAbstainInsteadOfScoringZero() {
        UncertaintyQuantifier.Assessment assessment =
                UncertaintyQuantifier.assess(0.8, 0.5, 0, 0, true, 0);
        assertTrue(assessment.abstain());
        assertFalse(assessment.reasons().isEmpty());
        assertTrue(assessment.text().contains("暂不下结论"));
    }

    @Test
    void smallEvidenceShouldAbstainEvenWhenPointIsExtreme() {
        UncertaintyQuantifier.Assessment assessment =
                UncertaintyQuantifier.assess(0.95, 0.5, 5, 5, true, 0);
        assertTrue(assessment.abstain());
        assertEquals("低", assessment.confidence());
    }

    @Test
    void enoughEvidenceAndClearSideShouldNotAbstain() {
        UncertaintyQuantifier.Assessment assessment =
                UncertaintyQuantifier.assess(0.2, 0.5, 40, 36, true, 0.02);
        assertFalse(assessment.abstain());
        assertEquals("高", assessment.confidence());
        assertTrue(assessment.riskInterval().upper() < 0.5);
    }

    @Test
    void intervalCrossingThresholdMustAbstain() {
        // 30 剂证据、点估计正好压线：区间必然跨过阈值，不能断言高风险
        UncertaintyQuantifier.Assessment assessment =
                UncertaintyQuantifier.assess(0.5, 0.5, 30, 20, true, 0.02);
        assertTrue(assessment.abstain());
        assertTrue(assessment.reasons().stream().anyMatch(r -> r.contains("跨过判定阈值")));
    }

    @Test
    void brokenCalibrationShouldBlockDecision() {
        UncertaintyQuantifier.Assessment assessment =
                UncertaintyQuantifier.assess(0.2, 0.5, 60, 55, true, 0.30);
        assertTrue(assessment.abstain());
        assertTrue(assessment.reasons().stream().anyMatch(r -> r.contains("校准误差过大")));
    }
}
