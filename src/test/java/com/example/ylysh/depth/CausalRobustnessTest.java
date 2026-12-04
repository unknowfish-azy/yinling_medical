package com.example.ylysh.depth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 因果稳健性：E-value 公式、显著性判断、负对照污染。
 */
class CausalRobustnessTest {

    @Test
    void eValueShouldMatchKnownFormula() {
        assertEquals(1.0, CausalRobustness.eValueForRiskRatio(1.0), 1e-9);
        assertEquals(3.4142, CausalRobustness.eValueForRiskRatio(2.0), 1e-3);
        // 保护效应先取倒数，强度与方向无关
        assertEquals(3.4142, CausalRobustness.eValueForRiskRatio(0.5), 1e-3);
        assertTrue(Double.isNaN(CausalRobustness.eValueForRiskRatio(0)));
    }

    @Test
    void biasToNullifyShouldCountStandardErrors() {
        assertEquals(5.0, CausalRobustness.biasToNullify(10, 2), 1e-9);
        assertTrue(Double.isInfinite(CausalRobustness.biasToNullify(10, 0)));
    }

    @Test
    void insignificantEffectShouldBeInconclusive() {
        CausalRobustness.Assessment assessment =
                CausalRobustness.assess(1, 2, 20, null, null);
        assertEquals("inconclusive", assessment.verdict());
        assertTrue(assessment.text().contains("未跨过 0"));
    }

    @Test
    void strongEffectShouldBeRobust() {
        // 10 个百分点、SE=2、SD=20 → 标准化差 0.5，E-value 约 2.5
        CausalRobustness.Assessment assessment =
                CausalRobustness.assess(10, 2, 20, null, null);
        assertEquals("robust", assessment.verdict());
        assertTrue(assessment.eValue() > 2.0, "E-value 应大于 2，实际 " + assessment.eValue());
    }

    @Test
    void weakEffectShouldBeFragile() {
        CausalRobustness.Assessment assessment =
                CausalRobustness.assess(2, 0.5, 80, null, null);
        assertEquals("fragile", assessment.verdict());
    }

    @Test
    void negativeControlShouldFlagContamination() {
        CausalRobustness.NegativeControl clean =
                CausalRobustness.negativeControl(1, 1, 10);
        assertFalse(clean.contaminated());

        CausalRobustness.NegativeControl contaminated =
                CausalRobustness.negativeControl(6, 1, 10);
        assertTrue(contaminated.contaminated());
        assertTrue(contaminated.text().contains("不能全部归因"));
    }

    @Test
    void missingSdShouldWarnInsteadOfGuessing() {
        CausalRobustness.Assessment assessment =
                CausalRobustness.assess(10, 2, 0, null, null);
        assertEquals("unknown", assessment.verdict());
        assertTrue(assessment.warnings().stream().anyMatch(w -> w.contains("缺少结局标准差")));
    }
}
