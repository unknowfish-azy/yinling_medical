package com.example.ylysh.agent;

import com.example.ylysh.entity.AgentAutomation;
import com.example.ylysh.service.AgentAutomationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("智能体代办：风险分级与自动化触发")
class AgentAutomationAndRiskTest {

    private final AgentAutomationService service =
            new AgentAutomationService(null, null, null, null, null, null, null);

    @Test
    @DisplayName("高风险动作必须二次确认，低风险动作按普通确认")
    void riskLevels() {
        assertEquals(AgentRiskPolicy.Level.HIGH, AgentRiskPolicy.of("family.unbind.request"));
        assertEquals(AgentRiskPolicy.Level.HIGH, AgentRiskPolicy.of("case.delete"));
        assertEquals(AgentRiskPolicy.Level.MEDIUM, AgentRiskPolicy.of("plan.create"));
        assertEquals(AgentRiskPolicy.Level.LOW, AgentRiskPolicy.of("elder.profile"));
        assertEquals(AgentRiskPolicy.Level.HIGH, AgentRiskPolicy.ofBatch(List.of(
                Map.of("tool", "task.create"), Map.of("tool", "family.member.remove"))));
    }

    @Test
    @DisplayName("每天规则只在配置时间前后 5 分钟内触发")
    void dailyDueWindow() {
        AgentAutomation rule = new AgentAutomation();
        rule.setTriggerType(AgentAutomation.TRIGGER_DAILY);
        rule.setTimeOfDay("08:00");

        assertTrue(service.isDue(rule, LocalDateTime.of(2026, 11, 23, 8, 3)));
        assertFalse(service.isDue(rule, LocalDateTime.of(2026, 11, 23, 8, 10)));
    }

    @Test
    @DisplayName("每周规则只在指定星期触发")
    void weeklyDue() {
        AgentAutomation rule = new AgentAutomation();
        rule.setTriggerType(AgentAutomation.TRIGGER_WEEKLY);
        rule.setDayOfWeek(1);
        rule.setTimeOfDay("09:00");

        // 2026-11-23 是周一
        assertTrue(service.isDue(rule, LocalDateTime.of(2026, 11, 23, 9, 1)));
        assertFalse(service.isDue(rule, LocalDateTime.of(2026, 11, 24, 9, 1)));
    }
}
