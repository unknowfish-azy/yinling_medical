package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 指标归属校验：数字不光要有出处，还要挂在正确的指标上。
 * <p>
 * 这组用例对应线上真实会出的错：工具里依从率 82、风险分 65，模型答"依从率 65%"。
 * 老口径只查"65 出现过没有"，65 确实在结果里（风险分），于是判为有据——
 * 家属看到的是一个有出处、但完全错误的结论。
 */
class AgentFactAttributionTest {

    private static Map<String, Object> facts(Map<String, Object> data, AgentFact... items) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", "工具摘要");
        result.put("data", data);
        return AgentFacts.attach(result, items);
    }

    @Test
    @DisplayName("把风险分的值写到依从率上，判为归属不一致")
    void valueFromAnotherMetricIsCaught() {
        List<Map<String, Object>> results = List.of(facts(Map.of("rate", 82, "score", 65),
                AgentFact.of("adherence", "依从率", 82, "%", "7d"),
                AgentFact.of("riskScore", "风险分", 65, "分", "14d")));

        GroundingGuard.Check check = GroundingGuard.check("近 7 天依从率 65%，建议今晚电话确认。", results);

        assertFalse(check.grounded(), "串位必须被拦下");
        assertEquals(List.of("65→依从率"), check.misattributed());
        assertTrue(check.ungrounded().isEmpty(), "65 确实出现过，不该被算成凭空编造");
    }

    @Test
    @DisplayName("同一批数据里各指标写对各值，全部通过")
    void correctAttributionPasses() {
        List<Map<String, Object>> results = List.of(facts(Map.of("rate", 82, "score", 65),
                AgentFact.of("adherence", "依从率", 82, "%", "7d"),
                AgentFact.of("riskScore", "风险分", 65, "分", "14d")));

        GroundingGuard.Check check = GroundingGuard.check("近 7 天依从率 82%，风险分 65，建议今晚电话确认。", results);

        assertTrue(check.grounded(), check.text());
        assertTrue(check.attributed() >= 2, "两个数字都应完成归属核对：" + check.attributed());
    }

    @Test
    @DisplayName("同一句里连报两个相关指标，不会被对方的名字带偏")
    void sharedSuffixDoesNotMisattribute() {
        List<Map<String, Object>> results = List.of(facts(Map.of("suspected", 2, "severe", 1),
                AgentFact.of("suspected", "疑似漏服", 2, "次", "7d"),
                AgentFact.of("severe", "严重漏服", 1, "次", "7d")));

        GroundingGuard.Check check = GroundingGuard.check("近 7 天疑似漏服 2 次、严重漏服 1 次。", results);

        assertTrue(check.grounded(), "共用后缀不能让 2 次挂到严重漏服上：" + check.misattributed());
    }

    @Test
    @DisplayName("依从率不可计算时，答复不能写出 0%")
    void unavailableRateCannotBeWrittenAsZero() {
        List<Map<String, Object>> results = List.of(facts(Map.of("due", 6),
                AgentFact.of("adherence", "依从率", (Number) null, "%", "7d"),
                AgentFact.of("due", "应服剂次", 6, "剂", "7d")));

        GroundingGuard.Check check = GroundingGuard.check("近 7 天依从率 0%，应服 6 剂。", results);

        assertFalse(check.grounded(), "没有结果时不许报 0%");
        assertTrue(check.misattributed().contains("0→依从率"), check.text());
    }

    @Test
    @DisplayName("工具没给事实槽位时，退回原有的存在性校验")
    void fallsBackToEvidenceCheck() {
        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("summary", "近 14 天依从率 82%");

        assertTrue(GroundingGuard.check("近 14 天依从率 82%。", List.of(legacy)).grounded());
        assertFalse(GroundingGuard.check("近 14 天依从率 85%。", List.of(legacy)).grounded());
    }

    @Test
    @DisplayName("数值格式化统一去掉多余的 .0，避免 82 与 82.0 互不匹配")
    void numberFormattingIsComparable() {
        assertEquals("82", AgentFact.format(82.0));
        assertEquals("82.5", AgentFact.format(82.46));
        assertEquals("100", AgentFact.ratio("adherence", "依从率", 1.0, "7d").value());
        assertTrue(AgentFact.of("riskScore", "风险分", 82, "分", "14d").matches("82.0"));
    }
}
