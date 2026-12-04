package com.example.ylysh.service;

import com.example.ylysh.entity.AlertRule;
import com.example.ylysh.mapper.AlertRuleMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 告警规则引擎：表达式求值、优先级与动作语义。
 */
@ExtendWith(MockitoExtension.class)
class AlertRuleServiceTest {

    @Mock
    private AlertRuleMapper mapper;

    private AlertRuleService service;

    @BeforeEach
    void setUp() {
        AlertRule emergency = rule("心率严重异常", "heart_rate", "#value > 120 || #value < 45",
                "danger", "emergency", 10, "心率 {value} bpm 异常");
        AlertRule ignore = rule("心率正常", "heart_rate", "#value >= 55 && #value <= 100",
                "normal", "ignore", 20, null);
        AlertRule ignoreAny = rule("默认不处理", "", "true", "normal", "ignore", 90, null);
        when(mapper.selectList(any())).thenReturn(List.of(emergency, ignore, ignoreAny));
        service = new AlertRuleService(mapper);
    }

    @Test
    void highHeartRateTriggersEmergencyWithRenderedContent() {
        AlertRuleService.Decision decision = service.evaluate("heart_rate", Map.of("value", 132));

        assertThat(decision).isNotNull();
        assertThat(decision.action()).isEqualTo("emergency");
        assertThat(decision.level()).isEqualTo("danger");
        assertThat(decision.content()).contains("132");
    }

    @Test
    void normalHeartRateIsIgnored() {
        AlertRuleService.Decision decision = service.evaluate("heart_rate", Map.of("value", 72));

        assertThat(decision).isNotNull();
        assertThat(decision.action()).isEqualTo("ignore");
        assertThat(decision.level()).isEqualTo("normal");
    }

    @Test
    void unmatchedValueFallsThroughToCallerFallback() {
        // 50 bpm 既不在紧急区间也不在正常区间，返回 null 交给调用方的兜底阈值
        assertThat(service.evaluate("heart_rate", Map.of("value", 50))).isNull();
    }

    @Test
    void ruleOfOtherEventTypeIsNotApplied() {
        // 默认规则事件类型为空，不会命中具体类型
        assertThat(service.evaluate("temp", Map.of("value", 360))).isNull();
    }

    private AlertRule rule(String name, String type, String expression,
                           String level, String action, int priority, String content) {
        AlertRule rule = new AlertRule();
        rule.setId((long) priority);
        rule.setName(name);
        rule.setEventType(type);
        rule.setExpression(expression);
        rule.setLevel(level);
        rule.setAction(action);
        rule.setPriority(priority);
        rule.setContent(content);
        rule.setEnabled(1);
        return rule;
    }
}
