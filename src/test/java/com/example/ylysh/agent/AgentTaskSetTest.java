package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("智能体任务级评测：人工操作要能被一句话接住")
class AgentTaskSetTest {

    @Test
    @DisplayName("任务集全部通过，覆盖绑定、交班、留言、通知、自动化等代办动作")
    void allTasksComplete() {
        Map<String, Object> report = AgentTaskSet.evaluate();
        assertEquals(report.get("total"), report.get("passed"),
                "未通过任务：" + report.get("items"));
        double rate = ((Number) report.get("completionRate")).doubleValue();
        assertEquals(100.0, rate, 0.001);
    }

    @Test
    @DisplayName("问服药频次不能被误判成设置自动化")
    void frequencyQuestionIsNotAutomation() {
        Map<String, Object> report = AgentTaskSet.evaluate();
        List<?> items = (List<?>) report.get("items");
        boolean checked = false;
        for (Object raw : items) {
            Map<?, ?> item = (Map<?, ?>) raw;
            if ("read-frequency".equals(item.get("id"))) {
                checked = true;
                assertTrue(Boolean.TRUE.equals(item.get("passed")), "问频次不应触发 automation.create");
            }
        }
        assertTrue(checked);
    }
}
