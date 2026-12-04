package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 声明剥离与合并口径回归。
 * <p>
 * 单工具输出必须自带声明，多工具拼接时又只能留一次——两头都靠这个类对齐，
 * 文案与 {@code DoseRules} 里的剂量提示保持一致。
 */
class AgentDisclaimerTest {

    @Test
    @DisplayName("剥掉句末声明，只留正文")
    void stripTail() {
        assertEquals("既往诊断 高血压",
                AgentDisclaimer.strip("既往诊断 高血压" + AgentDisclaimer.RECORD));
        assertEquals("既往诊断 高血压",
                AgentDisclaimer.strip("既往诊断 高血压" + AgentDisclaimer.DOSE));
        assertEquals("", AgentDisclaimer.strip(null));
        assertEquals("", AgentDisclaimer.strip("  "));
    }

    @Test
    @DisplayName("两段声明叠加也要剥干净，否则拼接后仍会重复")
    void stripNested() {
        String text = "正文" + AgentDisclaimer.DOSE + AgentDisclaimer.RECORD;
        assertEquals("正文", AgentDisclaimer.strip(text));
    }

    @Test
    @DisplayName("按固定顺序收集声明并去重")
    void collectInOrder() {
        assertEquals(List.of(AgentDisclaimer.RECORD),
                AgentDisclaimer.collect("正文" + AgentDisclaimer.RECORD));
        assertEquals(List.of(AgentDisclaimer.RECORD, AgentDisclaimer.DOSE),
                AgentDisclaimer.collect("甲" + AgentDisclaimer.DOSE + "乙" + AgentDisclaimer.RECORD),
                "顺序按声明类型固定，不随出现次序抖动");
        assertEquals(List.of(AgentDisclaimer.RECORD),
                AgentDisclaimer.collect("甲" + AgentDisclaimer.RECORD + "乙" + AgentDisclaimer.RECORD));
        assertEquals(List.of(), AgentDisclaimer.collect("没有声明"));
    }
}
