package com.example.ylysh.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 生成-校验-修订：复核结论解析、修订采纳与数字安全回退。 */
class AgentReasoningVerifierTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private static final List<Map<String, Object>> RESULTS = List.of(Map.<String, Object>of(
            "tool", "record.adherence",
            "summary", "近 7 天依从率 82%"));

    @Test
    void adoptsRevisionThatStaysGrounded() {
        AgentReasoningVerifier verifier = verifier("""
                ```json
                {"pass": false, "issues": ["缺少可执行建议"],
                 "revised": "依从率 82%，建议继续按医嘱服药，有异常及时联系社区医生。"}
                ```
                """);

        AgentReasoningVerifier.Verdict verdict = verifier.verify(
                "她最近吃药怎么样", RESULTS, "依从率 82%，按时服药。", check("依从率 82%，按时服药。"), null);

        assertFalse(verdict.passed());
        assertEquals(List.of("缺少可执行建议"), verdict.issues());
        assertNotNull(verdict.revised(), "复核器给出且数字校验不倒退时应采纳修订");
        assertTrue(verdict.revised().contains("建议"));
    }

    @Test
    void keepsOriginalWhenVerdictPasses() {
        AgentReasoningVerifier verifier = verifier(
                "{\"pass\": true, \"issues\": [], \"revised\": \"不应被采用\"}");

        AgentReasoningVerifier.Verdict verdict = verifier.verify(
                "她最近吃药怎么样", RESULTS, "依从率 82%，按时服药。", check("依从率 82%，按时服药。"), null);

        assertTrue(verdict.passed());
        assertNull(verdict.revised(), "pass=true 时不得替换原答复");
    }

    @Test
    void rejectsRevisionWithInventedNumber() {
        AgentReasoningVerifier verifier = verifier(
                "{\"pass\": false, \"issues\": [\"结论不够明确\"],"
                        + "\"revised\": \"依从率 95%，建议继续按医嘱服药。\"}");

        AgentReasoningVerifier.Verdict verdict = verifier.verify(
                "她最近吃药怎么样", RESULTS, "依从率 82%，按时服药。", check("依从率 82%，按时服药。"), null);

        assertNull(verdict.revised(), "修订稿出现工具数据之外的数字时必须拒绝");
        assertTrue(verdict.issues().stream().anyMatch(text -> text.contains("数字校验")));
    }

    @Test
    void malformedVerdictKeepsOriginal() {
        AgentReasoningVerifier verifier = verifier("我觉得这条回答还行");

        AgentReasoningVerifier.Verdict verdict = verifier.verify(
                "她最近吃药怎么样", RESULTS, "依从率 82%，按时服药。", check("依从率 82%，按时服药。"), null);

        assertFalse(verdict.passed());
        assertNull(verdict.revised());
        assertTrue(verdict.issues().contains("复核结果无法解析"));
    }

    @Test
    void disabledVerifierNeverCallsModel() {
        AgentReasoningVerifier verifier = new AgentReasoningVerifier(messages -> {
            throw new AssertionError("关闭自检时不应调用模型");
        }, objectMapper, false);

        AgentReasoningVerifier.Verdict verdict = verifier.verify(
                "她最近吃药怎么样", RESULTS, "依从率 82%，按时服药。", check("依从率 82%，按时服药。"), null);

        assertTrue(verdict.passed());
        assertNull(verdict.revised());
    }

    @Test
    void noEvidenceSkipsVerification() {
        AgentReasoningVerifier verifier = verifier(
                "{\"pass\": false, \"revised\": \"不应调用\"}");

        AgentReasoningVerifier.Verdict verdict = verifier.verify(
                "她最近吃药怎么样", List.of(), "依从率 82%，按时服药。", null, null);

        assertTrue(verdict.passed());
        assertNull(verdict.revised());
    }

    private AgentReasoningVerifier verifier(String response) {
        return new AgentReasoningVerifier(messages -> response, objectMapper, true);
    }

    private GroundingGuard.Check check(String reply) {
        return GroundingGuard.check(reply, RESULTS);
    }
}