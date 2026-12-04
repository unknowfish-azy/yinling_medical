package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 四段摘要：只做原文摘录，不新增事实，长度可控。
 */
class AgentSummaryComposerTest {

    @Test
    @DisplayName("四段标题齐全，关键数字与行动建议被保留")
    void shouldComposeFourSections() {
        AgentMemoryStore.Turn turn = new AgentMemoryStore.Turn(
                "她最近血压怎么样",
                "近 7 天血压平均 158/92，依从率 82%。建议每天早晚复测并记录。出现头痛要及时就医。");

        String summary = AgentSummaryComposer.compose(null, List.of(turn), 600);

        assertTrue(summary.contains("主诉求："));
        assertTrue(summary.contains("关键事实："));
        assertTrue(summary.contains("待办："));
        assertTrue(summary.contains("下一步："));
        assertTrue(summary.contains("158/92"), "关键数字必须保留：" + summary);
        assertTrue(summary.contains("依从率 82%"), "关键指标必须保留：" + summary);
        assertTrue(summary.contains("建议每天早晚复测"), "行动建议应进待办：" + summary);
        assertTrue(summary.length() <= 600);
    }

    @Test
    @DisplayName("无内容时四段都写（无），不抛异常")
    void shouldHandleEmptyInput() {
        String summary = AgentSummaryComposer.compose(null, List.of(), 600);

        assertTrue(summary.contains("主诉求：（无）"));
        assertTrue(summary.contains("关键事实：（无）"));
        assertTrue(summary.contains("待办：（无）"));
        assertTrue(summary.contains("下一步：（无）"));
    }

    @Test
    @DisplayName("重复压缩结果稳定，旧摘要内容不丢")
    void shouldBeDeterministicAndKeepExistingSummary() {
        AgentMemoryStore.Turn first = new AgentMemoryStore.Turn(
                "夜里按了呼救两次", "呼救 2 次，建议当天复盘原因。");
        String once = AgentSummaryComposer.compose(null, List.of(first), 600);
        String twice = AgentSummaryComposer.compose(once, List.of(), 600);

        assertEquals(once, twice, "同一输入重复压缩应稳定");
        assertTrue(twice.contains("呼救 2 次"), "旧摘要应保留：" + twice);
    }

    @Test
    @DisplayName("超长输入被压缩到预算内，且四段标题仍在")
    void shouldRespectMaxChars() {
        String answer = "血压 158/92，依从率 82%，漏服 1 次，呼救 2 次。"
                + "建议每天复测血压并记录。需要联系医生调整方案。请家属注意夜间陪护。".repeat(30);
        AgentMemoryStore.Turn turn = new AgentMemoryStore.Turn("她最近怎么样", answer);

        String summary = AgentSummaryComposer.compose(null, List.of(turn), 300);

        assertTrue(summary.length() <= 300, "摘要超长：" + summary.length());
        assertTrue(summary.contains("主诉求："));
        assertTrue(summary.contains("下一步："));
        assertFalse(summary.isBlank());
    }
}