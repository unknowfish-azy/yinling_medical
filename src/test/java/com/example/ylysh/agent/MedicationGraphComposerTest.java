package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 在服用药关系图组装：只做形状转换，不重新判断冲突。
 */
class MedicationGraphComposerTest {

    private static Map<String, Object> plan(String name, String criticality, String remindTime,
                                           String dosage, String ingredient) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("medicineName", name);
        row.put("criticality", criticality);
        row.put("remindTime", remindTime);
        row.put("dosage", dosage);
        row.put("ingredient", ingredient);
        row.put("mealAdvice", "餐后");
        return row;
    }

    private static Map<String, Object> conflict(String level, String category, String pair) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("level", level);
        row.put("levelText", "high".equals(level) ? "严重冲突" : "需谨慎");
        row.put("category", category);
        row.put("pair", pair);
        row.put("effect", "出血风险增加");
        row.put("advice", "监测 INR");
        return row;
    }

    private static Map<String, Object> view(List<Map<String, Object>> plans,
                                            List<Map<String, Object>> conflicts) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("activePlans", plans);
        data.put("conflicts", conflicts);
        return data;
    }

    @Test
    @DisplayName("没有在服药物时不画图，避免只有中心点的空图")
    void emptyPlans() {
        assertNull(MedicationGraphComposer.compose("王秀兰", null));
        assertNull(MedicationGraphComposer.compose("王秀兰", view(List.of(), List.of())));
    }

    @Test
    @DisplayName("两味药一个冲突：中心节点 + 两条在服边 + 一条冲突边")
    void basicGraph() {
        Map<String, Object> data = view(
                List.of(plan("华法林钠片", "L1", "08:00", "2.5mg", "华法林"),
                        plan("阿司匹林肠溶片", "L2", "12:00", "100mg", "阿司匹林")),
                List.of(conflict("high", "出血风险", "华法林钠片 + 阿司匹林肠溶片")));

        Map<String, Object> graph = MedicationGraphComposer.compose("王秀兰", data);
        assertNotNull(graph);

        List<Map<String, Object>> nodes = rows(graph.get("nodes"));
        List<Map<String, Object>> links = rows(graph.get("links"));
        assertEquals(3, nodes.size());
        assertEquals(3, links.size());
        assertEquals("elder:current", graph.get("center"));
        assertEquals("王秀兰", nodes.get(0).get("label"));

        Map<String, Integer> relationCount = new LinkedHashMap<>();
        for (Map<String, Object> link : links) {
            relationCount.merge(String.valueOf(link.get("relation")), 1, Integer::sum);
        }
        assertEquals(2, relationCount.get(MedicationGraphComposer.REL_TAKES));
        assertEquals(1, relationCount.get(MedicationGraphComposer.REL_INTERACTS));

        Map<String, Object> stats = asMap(graph.get("stats"));
        assertEquals(2, stats.get("drugCount"));
        assertEquals(1, stats.get("conflictCount"));
        assertEquals(1, stats.get("highCount"));
        assertEquals(1, stats.get("criticalCount"));
    }

    @Test
    @DisplayName("冲突双方都被标记，方便图上直接找到不能同服的两种药")
    void conflictMarksBothSides() {
        Map<String, Object> data = view(
                List.of(plan("华法林钠片", "L1", "08:00", "2.5mg", ""),
                        plan("阿司匹林肠溶片", "L3", "12:00", "100mg", "")),
                List.of(conflict("high", "出血风险", "华法林钠片 + 阿司匹林肠溶片")));

        List<Map<String, Object>> nodes = rows(MedicationGraphComposer.compose("王秀兰", data).get("nodes"));
        List<String> marked = new ArrayList<>();
        for (Map<String, Object> node : nodes) {
            if (Boolean.TRUE.equals(node.get("hasConflict"))) {
                marked.add(String.valueOf(node.get("label")));
            }
        }
        assertEquals(List.of("华法林钠片", "阿司匹林肠溶片"), marked);
        assertEquals("high", nodes.get(2).get("level"));
    }

    @Test
    @DisplayName("同名药的多条计划合并成一个节点，服用时间并列展示")
    void mergeSameMedicinePlans() {
        Map<String, Object> data = view(
                List.of(plan("二甲双胍缓释片", "L2", "08:00", "0.5g", "二甲双胍"),
                        plan("二甲双胍缓释片", "L2", "20:00", "0.5g", "二甲双胍")),
                List.of());

        List<Map<String, Object>> nodes = rows(MedicationGraphComposer.compose("王秀兰", data).get("nodes"));
        assertEquals(2, nodes.size());
        String detail = String.valueOf(nodes.get(1).get("detail"));
        assertTrue(detail.contains("08:00、20:00"), "时间应合并展示，实际：" + detail);
    }

    @Test
    @DisplayName("拆不出两味药的 pair 或被合并成自环的冲突都不画边")
    void skipUnusableConflicts() {
        Map<String, Object> data = view(
                List.of(plan("二甲双胍缓释片", "L2", "08:00", "0.5g", "二甲双胍")),
                List.of(conflict("high", "重复用药", "二甲双胍缓释片 + 二甲双胍缓释片"),
                        conflict("high", "格式异常", "只有一味药")));

        Map<String, Object> graph = MedicationGraphComposer.compose("王秀兰", data);
        List<Map<String, Object>> links = rows(graph.get("links"));
        assertEquals(1, links.size(), "只剩中心节点到药品的在服边");
        assertEquals(MedicationGraphComposer.REL_TAKES, links.get(0).get("relation"));
        assertEquals(0, asMap(graph.get("stats")).get("conflictCount"));
    }

    @Test
    @DisplayName("冲突里出现的药不在在服清单时不画边，防止图上出现孤立药名")
    void conflictDrugMissing() {
        Map<String, Object> data = view(
                List.of(plan("华法林钠片", "L1", "08:00", "2.5mg", "华法林")),
                List.of(conflict("high", "出血风险", "华法林钠片 + 西柚")));

        Map<String, Object> graph = MedicationGraphComposer.compose("王秀兰", data);
        assertEquals(1, rows(graph.get("links")).size());
        assertEquals(0, asMap(graph.get("stats")).get("conflictCount"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Object value) {
        return (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }
}
