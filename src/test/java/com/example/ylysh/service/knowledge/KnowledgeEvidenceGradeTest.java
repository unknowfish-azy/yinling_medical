package com.example.ylysh.service.knowledge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 证据分级回归：官方说明书/指南 + 复核日期为 A；有来源但非权威为 B；缺证据或过期一律 C。
 */
class KnowledgeEvidenceGradeTest {

    @Test
    @DisplayName("官方说明书与权威指南评为 A")
    void officialSourcesAreGradeA() {
        assertEquals(KnowledgeEvidenceGrade.A, KnowledgeEvidenceGrade.of(
                "药品说明书通用规范", "国家药品监督管理局", "2026-11-14", false));
        assertEquals(KnowledgeEvidenceGrade.A, KnowledgeEvidenceGrade.of(
                "《中国高血压防治指南》", "中国高血压防治指南修订委员会", "2026-11-14", false));
        assertEquals(KnowledgeEvidenceGrade.A, KnowledgeEvidenceGrade.of(
                "《老年人多重用药安全管理专家共识》", "中华医学会老年医学分会", "2026-11-14", false));
    }

    @Test
    @DisplayName("非权威来源但已复核评为 B")
    void reviewedGeneralSourcesAreGradeB() {
        assertEquals(KnowledgeEvidenceGrade.B, KnowledgeEvidenceGrade.of(
                "公开教材与开源文档", "公开教材/开源社区", "2026-11-14", false));
        assertEquals(KnowledgeEvidenceGrade.B, KnowledgeEvidenceGrade.of(
                "药品说明书通用规范", "", "2026-11-14", false));
        assertEquals(KnowledgeEvidenceGrade.B, KnowledgeEvidenceGrade.of(
                "", "中华医学会老年医学分会", "2026-11-14", false));
    }

    @Test
    @DisplayName("过期、未复核或来源缺失评为 C")
    void missingOrStaleEvidenceIsGradeC() {
        assertEquals(KnowledgeEvidenceGrade.C, KnowledgeEvidenceGrade.of(
                "《中国高血压防治指南》", "中国高血压防治指南修订委员会", "2026-11-14", true));
        assertEquals(KnowledgeEvidenceGrade.C, KnowledgeEvidenceGrade.of(
                "药品说明书通用规范", "国家药品监督管理局", "", false));
        assertEquals(KnowledgeEvidenceGrade.C, KnowledgeEvidenceGrade.of(
                "", "", "", false));
    }

    @Test
    @DisplayName("只有 A/B 级证据可以支撑高风险用药表述")
    void onlyStrongEvidenceSupportsHighRiskAdvice() {
        assertTrue(KnowledgeEvidenceGrade.supportsHighRiskAdvice(KnowledgeEvidenceGrade.A));
        assertTrue(KnowledgeEvidenceGrade.supportsHighRiskAdvice(KnowledgeEvidenceGrade.B));
        assertFalse(KnowledgeEvidenceGrade.supportsHighRiskAdvice(KnowledgeEvidenceGrade.C));
        assertFalse(KnowledgeEvidenceGrade.supportsHighRiskAdvice(""));
        assertFalse(KnowledgeEvidenceGrade.supportsHighRiskAdvice(null));
    }
}