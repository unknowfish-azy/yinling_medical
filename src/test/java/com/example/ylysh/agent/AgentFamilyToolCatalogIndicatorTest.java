package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("报告指标抽取")
class AgentFamilyToolCatalogIndicatorTest {

    @Test
    @DisplayName("常见指标按「名称+数值」抽出，保留单位")
    void extractCommonIndicators() {
        List<String> out = new ArrayList<>();
        AgentFamilyToolCatalog.collectIndicators(out,
                "血压 150/92 mmHg，空腹血糖 7.8，总胆固醇6.2，尿酸 480，糖化血红蛋白 7.2%");
        assertEquals(5, out.size());
        assertTrue(out.contains("血压 150/92 mmHg"));
        assertTrue(out.contains("空腹血糖 7.8 mmol/L"));
        assertTrue(out.contains("总胆固醇 6.2 mmol/L"));
        assertTrue(out.contains("尿酸 480 μmol/L"));
        assertTrue(out.contains("糖化血红蛋白 7.2 %"));
    }

    @Test
    @DisplayName("报告细分：标题里的检查词识别为子类型，相关指标排在前面")
    void reportSubtypesAndPriority() {
        List<String> subtypes = AgentFamilyToolCatalog.reportSubtypes(
                "血脂+肝功能化验单", "总胆固醇 6.2，ALT 58，血压 150/92");
        assertTrue(subtypes.contains("血脂"));
        assertTrue(subtypes.contains("肝功能"));

        List<String> out = new ArrayList<>();
        AgentFamilyToolCatalog.collectIndicators(out,
                "总胆固醇 6.2，ALT 58，血压 150/92", List.of("lipid", "liver"));
        assertEquals(3, out.size());
        assertTrue(out.get(0).startsWith("总胆固醇"));
        assertTrue(out.get(1).startsWith("谷丙转氨酶"));
        assertTrue(out.get(2).startsWith("血压"), "类型外的指标仍保留，排在后面");
    }

    @Test
    @DisplayName("血常规与肾功能指标可抽取，HbA1c 不被误当成血红蛋白")
    void bloodAndKidneyIndicators() {
        List<String> out = new ArrayList<>();
        AgentFamilyToolCatalog.collectIndicators(out,
                "白细胞 11.2，血红蛋白 105，血小板 180，肌酐 96，尿素氮 8.1，HbA1c 7.4%");
        assertTrue(out.contains("白细胞 11.2 ×10⁹/L"));
        assertTrue(out.contains("血红蛋白 105 g/L"));
        assertTrue(out.contains("血小板 180 ×10⁹/L"));
        assertTrue(out.contains("肌酐 96 μmol/L"));
        assertTrue(out.contains("尿素氮 8.1 mmol/L"));
        assertTrue(out.contains("糖化血红蛋白 7.4 %"));
        assertTrue(out.stream().noneMatch(line -> line.startsWith("血红蛋白 4")),
                "HbA1c 不应被误抽成血红蛋白");
    }

    @Test
    @DisplayName("扩展指标：肝功能、肾功能、血糖、炎症指标都能抽取")
    void expandedPanels() {
        List<String> out = new ArrayList<>();
        AgentFamilyToolCatalog.collectIndicators(out,
                "白蛋白 38，总蛋白 70，碱性磷酸酶 120，GGT 72，直接胆红素 8，"
                        + "胱抑素C 1.2，随机血糖 11.1，CRP 18",
                List.of("liver", "kidney", "glucose", "inflammation"));
        assertTrue(out.contains("白蛋白 38 g/L"));
        assertTrue(out.contains("总蛋白 70 g/L"));
        assertTrue(out.contains("碱性磷酸酶 120 U/L"));
        assertTrue(out.contains("谷氨酰转肽酶 72 U/L"));
        assertTrue(out.contains("直接胆红素 8 μmol/L"));
        assertTrue(out.contains("胱抑素C 1.2 mg/L"));
        assertTrue(out.contains("随机血糖 11.1 mmol/L"));
        assertTrue(out.contains("C反应蛋白 18 mg/L"));
    }

    @Test
    @DisplayName("报告细分：备注参与识别，类型按首次出现顺序展示")
    void subtypeOrderAndNote() {
        List<String> subtypes = AgentFamilyToolCatalog.reportSubtypes(
                "血脂+肝功能", "总胆固醇 6.2，ALT 58", "白蛋白 38，GGT 72");
        assertEquals(List.of("血脂", "肝功能"), subtypes);

        List<String> fromNote = AgentFamilyToolCatalog.reportSubtypes(
                "化验单", "总胆固醇 6.2", "ALT 58");
        assertTrue(fromNote.contains("肝功能"), "备注里的指标也要参与类型识别");
    }

    @Test
    @DisplayName("按类型筛档案：只留同类报告，并按就诊日期从新到旧")
    void filterCasesBySubtype() {
        java.util.Map<String, Object> oldLipid = new java.util.HashMap<>();
        oldLipid.put("title", "血脂化验单");
        oldLipid.put("visitDate", "2026-03-01");
        java.util.Map<String, Object> newLipid = new java.util.HashMap<>();
        newLipid.put("title", "血脂化验单");
        newLipid.put("visitDate", "2026-11-01");
        java.util.Map<String, Object> blood = new java.util.HashMap<>();
        blood.put("title", "血常规");
        blood.put("visitDate", "2026-10-01");

        List<java.util.Map<String, Object>> result = AgentFamilyToolCatalog.filterCasesBySubtype(
                List.of(oldLipid, blood, newLipid), List.of("血脂"), 5);
        assertEquals(2, result.size());
        assertEquals("2026-11-01", result.get(0).get("visitDate"));
    }

    @Test
    @DisplayName("同一指标在摘要和备注重复出现时只保留第一条")
    void dedupeIndicatorByLabel() {
        List<String> out = new ArrayList<>();
        AgentFamilyToolCatalog.collectIndicators(out, "总胆固醇 6.2，尿酸 480");
        AgentFamilyToolCatalog.collectIndicators(out, "总胆固醇 6.0");
        assertEquals(2, out.size());
        assertTrue(out.contains("总胆固醇 6.2 mmol/L"));
        assertFalse(out.contains("总胆固醇 6.0 mmol/L"));
    }

    @Test
    @DisplayName("对比只取当前报告之前出的报告，同一天也不算上次")
    void earlierReport() {
        assertTrue(AgentFamilyToolCatalog.isEarlierReport("2026-11-20", "2026-05-20"));
        assertFalse(AgentFamilyToolCatalog.isEarlierReport("2026-05-20", "2026-11-20"));
        assertFalse(AgentFamilyToolCatalog.isEarlierReport("2026-11-20", "2026-11-20"));
        assertTrue(AgentFamilyToolCatalog.isEarlierReport(null, "2026-11-20"));
    }

    @Test
    @DisplayName("指标对比：单值算差值，血压组合值只展示上次值")
    void compareIndicators() {
        List<String> current = List.of(
                "总胆固醇 6.2 mmol/L", "血压 150/92 mmHg", "尿酸 480 μmol/L");
        List<String> previous = List.of(
                "总胆固醇 5.4 mmol/L", "血压 140/90 mmHg", "尿酸 500 μmol/L");
        List<String> lines = AgentFamilyToolCatalog.compareIndicators(current, previous);
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).contains("↑0.8"));
        assertTrue(lines.get(1).contains("上次 140/90"));
        assertFalse(lines.get(1).contains("↑"), "血压组合值不计算差值");
        assertTrue(lines.get(2).contains("↓20"));
    }

    @Test
    @DisplayName("指标对比：同指标取最近一次历史值，缺失指标不硬凑")
    void compareIndicatorsUsesNearestPrevious() {
        List<String> current = List.of("总胆固醇 6.2 mmol/L", "尿酸 480 μmol/L");
        List<String> previous = List.of("总胆固醇 5.8 mmol/L", "总胆固醇 6.0 mmol/L");
        List<String> lines = AgentFamilyToolCatalog.compareIndicators(current, previous);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("上次 5.8"), "应取传入顺序里最近的一次");
    }

    @Test
    @DisplayName("没有明确数值时不硬猜，避免把建议当指标")
    void ignoreVagueText() {
        List<String> out = new ArrayList<>();
        AgentFamilyToolCatalog.collectIndicators(out,
                "建议低盐饮食，复查血压和血糖，必要时调整用药。");
        assertTrue(out.isEmpty());
    }
}
