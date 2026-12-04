package com.example.ylysh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 剂量规则：过敏、肾功能、肝功能、日剂量上限、重复成分五类判断。
 * 重点是「信息不足要说信息不足」，而不是默认正常。
 */
class DoseRulesTest {

    private DoseRules.DrugInfo drug(String name, String ingredient, String criticality,
                                    String maxDaily, String unit) {
        return new DoseRules.DrugInfo(name, ingredient, criticality, "1mg",
                maxDaily == null ? null : new BigDecimal(maxDaily), unit, "不限",
                "eGFR<30 需减量并监测", "肝功能不全慎用", "老年起始剂量减半", "测试数据");
    }

    private DoseRules.Clinical clinical(String allergies, String egfr, String alt, String childPugh, Integer age) {
        return new DoseRules.Clinical(age,
                new BigDecimal("55"),
                egfr == null ? null : new BigDecimal(egfr),
                alt == null ? null : new BigDecimal(alt),
                childPugh, allergies);
    }

    @Test
    @DisplayName("过敏史命中同成分：直接 block，并给出处置建议")
    void allergyConflictBlocks() {
        DoseRules.Verdict verdict = DoseRules.check(
                drug("华法林", "华法林", "L1", "10", "mg"),
                clinical("华法林,青霉素", "80", "30", "A", 78),
                "2.5mg", 1, List.of());
        assertEquals(DoseRules.BLOCK, verdict.level());
        assertTrue(verdict.summary().contains("过敏史"));
        assertTrue(verdict.summary().contains("暂不服用"));
        assertTrue(verdict.summary().contains("不替代医嘱"));
    }

    @Test
    @DisplayName("重度肾功能不全：warn 并带上 eGFR 数值")
    void severeRenalImpairmentWarns() {
        DoseRules.Verdict verdict = DoseRules.check(
                drug("二甲双胍", "二甲双胍", "L1", "2", "g"),
                clinical(null, "26", "30", "A", 72),
                "0.5g", 2, List.of());
        assertEquals(DoseRules.WARN, verdict.level());
        assertTrue(verdict.summary().contains("重度肾功能不全"));
        assertTrue(verdict.summary().contains("26"));
    }

    @Test
    @DisplayName("日剂量略超上限是 warn，明显超限才 block")
    void doseCeilingLevels() {
        DoseRules.DrugInfo glimepiride = drug("格列美脲", "格列美脲", "L1", "6", "mg");

        DoseRules.Verdict slightOver = DoseRules.check(glimepiride,
                clinical(null, "90", "20", "A", 70), "3.5mg", 2, List.of());
        assertEquals(DoseRules.WARN, slightOver.level(), "7mg 超过 6mg 上限未到 1.2 倍，先提示确认");

        DoseRules.Verdict wayOver = DoseRules.check(glimepiride,
                clinical(null, "90", "20", "A", 70), "5mg", 2, List.of());
        assertEquals(DoseRules.BLOCK, wayOver.level(), "10mg 超上限 1.6 倍，应直接拦");
    }

    @Test
    @DisplayName("临床档案缺失：返回 unknown 且标记 profileMissing")
    void missingProfileIsUnknown() {
        DoseRules.Verdict verdict = DoseRules.check(
                drug("氨氯地平", "氨氯地平", "L2", "10", "mg"),
                clinical(null, null, null, null, null),
                "5mg", 1, List.of());
        assertEquals(DoseRules.UNKNOWN, verdict.level());
        assertTrue(verdict.profileMissing());
        assertTrue(verdict.summary().contains("信息"));
    }

    @Test
    @DisplayName("单位不可换算时只给提示，不做上限判断也不抛异常")
    void incompatibleUnitFallsBackToInfo() {
        DoseRules.Verdict verdict = DoseRules.check(
                drug("氨氯地平", "氨氯地平", "L2", "10", "mg"),
                clinical(null, "90", "20", "A", 70),
                "1片", 1, List.of());
        assertEquals(DoseRules.OK, verdict.level());
        assertTrue(verdict.findings().stream()
                .anyMatch(finding -> finding.message().contains("不可直接换算")));
    }

    @Test
    @DisplayName("同一成分跨品牌重复用药：warn")
    void duplicateIngredientWarns() {
        DoseRules.Verdict verdict = DoseRules.check(
                drug("二甲双胍", "二甲双胍", "L1", "2", "g"),
                clinical(null, "90", "20", "A", 70),
                "0.5g", 1, List.of("格华止"));
        assertEquals(DoseRules.WARN, verdict.level());
        assertTrue(verdict.summary().contains("重复用药"));
    }

    @Test
    @DisplayName("儿童剂量按体重不参与判断时，L1 关键药仍给出关键性提示")
    void criticalDrugAddsInfo() {
        DoseRules.Verdict verdict = DoseRules.check(
                drug("地高辛", "地高辛", "L1", "0.25", "mg"),
                clinical(null, "90", "20", "A", 70),
                "0.125mg", 1, List.of());
        assertTrue(verdict.findings().stream()
                .anyMatch(finding -> "关键性".equals(finding.item())));
        assertFalse(verdict.summary().isBlank());
    }
}
