package com.example.ylysh.eda;

import com.example.ylysh.agent.AgentTool;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 参数与返回校验：宁可拒绝，也不把臆造参数悄悄丢掉。
 */
class EdaParamValidatorTest {

    private EdaToolSpec spec() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("days", Map.of("type", "integer", "description", "天数"));
        params.put("query", Map.of("type", "string", "description", "关键词"));
        params.put("flag", Map.of("type", "boolean", "description", "开关"));
        AgentTool tool = new AgentTool("demo.tool", "演示工具", "仅用于测试", false, params,
                context -> Map.of("summary", "ok"));
        return new EdaToolSpec(tool, "1.0", EdaRiskLevel.LOW, 1000);
    }

    @Test
    @DisplayName("未知参数直接拒绝")
    void rejectUnknownParam() {
        Map<String, Object> params = Map.of("limit", 10);
        EdaPlanException e = assertThrows(EdaPlanException.class,
                () -> EdaParamValidator.sanitize(spec(), params));
        assertEquals(EdaErrorCode.INVALID_INPUT, e.code());
    }

    @Test
    @DisplayName("数值字符串转数值，类型不符则拒绝")
    void coerceNumbers() {
        Map<String, Object> clean = EdaParamValidator.sanitize(spec(), Map.of("days", "7"));
        assertEquals(7, clean.get("days"));

        EdaPlanException e = assertThrows(EdaPlanException.class,
                () -> EdaParamValidator.sanitize(spec(), Map.of("days", "七天")));
        assertEquals(EdaErrorCode.INVALID_INPUT, e.code());
    }

    @Test
    @DisplayName("布尔值接受 true/false 字符串，其余拒绝")
    void coerceBoolean() {
        assertEquals(true, EdaParamValidator.sanitize(spec(), Map.of("flag", "true")).get("flag"));
        assertThrows(EdaPlanException.class,
                () -> EdaParamValidator.sanitize(spec(), Map.of("flag", "是")));
    }

    @Test
    @DisplayName("空参数返回空表，不报错")
    void emptyParams() {
        assertTrue(EdaParamValidator.sanitize(spec(), null).isEmpty());
        assertTrue(EdaParamValidator.sanitize(spec(), Map.of()).isEmpty());
    }

    @Test
    @DisplayName("返回必须有非空 summary")
    void requireSummary() {
        assertThrows(EdaPlanException.class,
                () -> EdaParamValidator.validateResult(spec(), Map.of()));
        assertThrows(EdaPlanException.class,
                () -> EdaParamValidator.validateResult(spec(), Map.of("summary", "  ")));
        EdaParamValidator.validateResult(spec(), Map.of("summary", "正常"));
    }

    @Test
    @DisplayName("写操作一律判为高风险，需要人工确认")
    void mutatingIsHighRisk() {
        AgentTool mutating = new AgentTool("demo.write", "写操作", "写入数据", true,
                context -> Map.of("summary", "ok"));
        EdaRiskLevel risk = EdaToolCatalog.riskOf(mutating);
        assertEquals(EdaRiskLevel.HIGH, risk);
        assertTrue(risk.requiresConfirmation());
    }

    @Test
    @DisplayName("灰度分桶稳定：同一任务永远在同一侧")
    void grayBucketStable() {
        assertTrue(EdaConfigResolver.hit(100, "T1:PROMPT"));
        assertTrue(!EdaConfigResolver.hit(0, "T1:PROMPT"));
        boolean first = EdaConfigResolver.hit(30, "T20261117:PROMPT");
        for (int i = 0; i < 10; i++) {
            assertEquals(first, EdaConfigResolver.hit(30, "T20261117:PROMPT"));
        }
    }
}
