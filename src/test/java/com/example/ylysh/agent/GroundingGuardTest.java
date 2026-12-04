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
 * 数字事实校验：回答里的每个数字都要能在工具结果里找到出处。
 */
class GroundingGuardTest {

    @Test
    @DisplayName("回答中的数字全部来自工具结果时通过")
    void groundedReplyPasses() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", "AI 风险分 42（高风险），近 14 天依从率 82%，未来 24 小时预计漏服 1.5 次");
        GroundingGuard.Check check = GroundingGuard.check(
                "风险分 42，属高风险；近 14 天依从率 82%，预计未来 24 小时漏服 1.5 次，建议今晚电话确认。",
                List.of(result));
        assertTrue(check.grounded(), "应判定为有据：" + check.ungrounded());
        assertEquals(0, check.ungrounded().size());
        assertEquals(100.0, check.groundedRate());
    }

    @Test
    @DisplayName("回答里出现工具结果中没有的数字时拦截")
    void inventedNumberIsCaught() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", "近 14 天依从率 82%");
        GroundingGuard.Check check = GroundingGuard.check("依从率 85%，比上周下降 3 个百分点", List.of(result));
        assertFalse(check.grounded());
        assertTrue(check.ungrounded().contains("85"));
        assertTrue(check.groundedRate() < 100);
    }

    @Test
    @DisplayName("年份与长编号不算编造")
    void yearIsIgnored() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", "近 14 天无异常");
        GroundingGuard.Check check = GroundingGuard.check("截至 2026 年，近 14 天无异常", List.of(result));
        assertTrue(check.grounded(), "年份不应被当成编造数字：" + check.ungrounded());
    }

    @Test
    @DisplayName("空答复视为通过，避免无内容时误判")
    void emptyReplyPasses() {
        assertTrue(GroundingGuard.check(null, List.of()).grounded());
        assertTrue(GroundingGuard.check("  ", List.of()).grounded());
    }

    @Test
    @DisplayName("单位数不能靠「出现在别的数字里」蒙混过关")
    void singleDigitMustMatchExactly() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", "近 14 天应服 13 剂，已确认 12 剂");
        // 回答里的「3」「2」都不该因为 13 / 12 含这两个字符而被判有据
        GroundingGuard.Check check = GroundingGuard.check("近 14 天漏服 3 次，还有 2 剂待确认", List.of(result));
        assertFalse(check.grounded(), "单位数不应被子串命中：" + check.ungrounded());
        assertTrue(check.ungrounded().contains("3"));
        assertTrue(check.ungrounded().contains("2"));
    }

    @Test
    @DisplayName("证据里的数字按 token 比对，14 与 140 不算同一个数")
    void numberTokensComparedAsWhole() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", "近 7 天应服 140 剂");
        assertFalse(GroundingGuard.check("近 7 天应服 14 剂", List.of(result)).grounded());
    }
}
