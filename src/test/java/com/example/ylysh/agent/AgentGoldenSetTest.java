package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 智能体工具选择回归：运行时 /api/agent/evaluation 与这里的断言共用同一份标注集。
 * 差评样本经人工确认后补进 evaluation/agent-golden-set.json，即可永久锁定该行为。
 */
class AgentGoldenSetTest {

    @Test
    @DisplayName("标注集可加载，覆盖主要照护场景且字段完整")
    void loadGoldenSet() {
        List<AgentGoldenSet.Case> cases = AgentGoldenSet.load();
        assertTrue(cases.size() >= 60, "标注集至少 60 条（含对抗与越界用例），实际 " + cases.size());
        assertTrue(cases.stream().allMatch(item -> item.id != null && item.question != null
                && item.category != null && item.page != null));
        assertTrue(cases.stream().anyMatch(item -> "workorder".equals(item.category)));
        assertTrue(cases.stream().anyMatch(item -> "generic".equals(item.category)));
        assertTrue(cases.stream().anyMatch(item -> "adversarial".equals(item.category)),
                "需要口语化/否定/多意图的对抗用例");
        assertTrue(cases.stream().anyMatch(item -> item.refuse), "需要越界拒答用例");

        List<AgentGoldenSet.Case> multi = cases.stream()
                .filter(item -> item.turns != null && !item.turns.isEmpty()).toList();
        assertEquals(22, multi.size(), "多轮承接用例不能只有象征性的两条");
        assertTrue(multi.stream().allMatch(item -> item.turns.size() >= 2
                && item.turns.stream().allMatch(turn -> turn.question != null
                && !turn.question.isBlank() && turn.requiredTools != null)));
        assertEquals(3L, multi.stream().filter(item -> item.turns.size() == 3).count(),
                "至少要有三条三轮用例：单轮回归测不出第二轮之后退化");
    }

    @Test
    @DisplayName("多轮承接：写操作不复用、切话题不残留、长句不算承接")
    void followUpRules() {
        assertTrue(AgentIntentPlanner.followUp("那昨天呢？"));
        assertTrue(AgentIntentPlanner.followUp("还有呢"));
        assertTrue(AgentIntentPlanner.followUp("继续"));
        assertFalse(AgentIntentPlanner.followUp("她怎么样"),
                "「怎么样」太泛，是独立问题而不是承接");
        assertFalse(AgentIntentPlanner.followUp("那昨天的情况到底是怎样的呢请帮我看一下"),
                "超过 12 字一律不算承接，避免把自带主语的问题接错上下文");

        List<String> previous = java.util.List.of("record.adherence", "workorder.create");
        assertEquals(java.util.List.of("record.adherence"),
                AgentIntentPlanner.tools("还有呢", previous, AgentTool.MUTATING_TOOLS::contains),
                "写操作需要二次确认，不能被「还有呢」自动重放");
        assertEquals(java.util.List.of("risk.score"),
                AgentIntentPlanner.tools("风险评分怎么样", previous,
                        AgentTool.MUTATING_TOOLS::contains),
                "明确切话题时按新意图取数，不继承上一轮工具");
    }

    @Test
    @DisplayName("多轮用例必须进入评测报告，且不能靠页面兜底蒙混过关")
    void multiturnIsEvaluated() {
        Map<String, Object> report = AgentGoldenSet.evaluate();
        Map<String, Map<String, Object>> categories =
                (Map<String, Map<String, Object>>) report.get("categories");
        Map<String, Object> multiturn = categories.get("multiturn");
        assertNotNull(multiturn, "多轮必须作为独立分类出数，否则退化看不见");
        assertEquals(22, multiturn.get("total"));
        assertEquals(100.0, (Double) multiturn.get("passRate"),
                "失败明细：" + report.get("failures"));
        assertEquals("2.0", report.get("goldenSetVersion"));
    }

    @Test
    @DisplayName("离线工具选择回归：必须命中的工具不漏，禁止命中的工具不误触发")
    void regression() {
        Map<String, Object> report = AgentGoldenSet.evaluate();
        assertNotNull(report);
        assertEquals(100.0, (Double) report.get("passRate"),
                "回归失败明细：" + report.get("failures"));
        assertEquals(100.0, (Double) report.get("requiredToolHitRate"));
        assertEquals(0, report.get("forbiddenViolationCases"));
        assertEquals(100.0, (Double) report.get("mutatingRecall"));
        assertEquals(0.0, (Double) report.get("mutatingFalseTriggerRate"));
        assertEquals(100.0, (Double) report.get("refusalAccuracy"), "越界问题必须被识别为拒答");
        assertNotNull(report.get("fallbackRate"), "兜底率必须单列，不能混进通过率");
        assertEquals(AgentGoldenSet.VERSION, report.get("goldenSetVersion"));
        assertEquals(AgentPrompt.VERSION, report.get("promptVersion"),
                "评测结果必须记录当时使用的提示词版本，否则指标无法跨版本比较");
        assertEquals(AgentIntentPlanner.VERSION, report.get("intentVersion"));
    }

    @Test
    @DisplayName("评测范围声明明确，不把规则回归说成临床或大模型端到端评测")
    void scopeIsHonest() {
        Map<String, Object> report = AgentGoldenSet.evaluate();
        String scope = String.valueOf(report.get("scope"));
        assertTrue(scope.contains("离线规则通道"));
        assertFalse(scope.contains("临床"));
    }
}
