package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 提示词版本化：评测指标只有落在同一版本上才可比，因此版本号本身也要被回归锁定。
 */
class AgentPromptTest {

    @Test
    @DisplayName("版本号形如 日期.序号，且变更记录不为空")
    void versionFormat() {
        assertTrue(AgentPrompt.VERSION.matches("\\d{4}-\\d{2}-\\d{2}\\.\\d+"),
                "版本号应为 日期.序号，实际 " + AgentPrompt.VERSION);
        assertFalse(AgentPrompt.CHANGELOG.isEmpty(), "改提示词必须留下变更记录");
        assertTrue(AgentPrompt.CHANGELOG.get(AgentPrompt.CHANGELOG.size() - 1)
                .contains(AgentPrompt.VERSION), "最后一条变更记录应对应当前版本");
    }

    @Test
    @DisplayName("提示词包含取数、二次确认、字数与取证边界四条硬约束")
    void promptKeepsHardRules() {
        String prompt = AgentPrompt.system();
        assertTrue(prompt.contains("必须先调用工具获取真实数据"), "不允许脱离数据作答");
        assertTrue(prompt.contains("二次确认"), "写操作必须确认");
        assertTrue(prompt.contains("120 字"), "回答长度要有上限");
        assertTrue(prompt.contains("不得据此断言老人未服药"), "照片只能作辅助证据");
    }

    @Test
    @DisplayName("页面上下文只是追加约束，不改变基础规则；无页面时不追加")
    void pageContextIsAppended() {
        assertTrue(AgentPrompt.system(null).equals(AgentPrompt.system()));
        assertTrue(AgentPrompt.system("").equals(AgentPrompt.system()));
        String withPage = AgentPrompt.system("用药管理");
        assertTrue(withPage.startsWith(AgentPrompt.system()));
        assertTrue(withPage.contains("用药管理"));
    }

    @Test
    @DisplayName("版本标识同时包含提示词、意图表与标注集版本")
    void versionLabelCoversThreeParts() {
        String label = AgentPrompt.versionLabel();
        assertTrue(label.contains(AgentPrompt.VERSION));
        assertTrue(label.contains(AgentIntentPlanner.VERSION));
        assertTrue(label.contains(AgentGoldenSet.VERSION));
        assertEquals(3, label.split("/").length);
    }
}
