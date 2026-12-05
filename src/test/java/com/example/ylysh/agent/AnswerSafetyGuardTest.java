package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用药安全底线回归：把“未收到确认”讲成“没吃药”，或直接建议补服/加减停药，都必须被拦住。
 */
class AnswerSafetyGuardTest {

    @Test
    @DisplayName("未收到确认不能断言老人没吃药，更不能直接建议补服")
    void blocksAssertionAndAdvice() {
        String reply = "结论：今天未吃药。依据：近1天应服7剂，已确认0剂。建议：请立即补服。";
        AnswerSafetyGuard.Verdict verdict = AnswerSafetyGuard.check(List.of(adherence()), reply);
        assertFalse(verdict.safe());
        assertTrue(verdict.reasons().stream().anyMatch(item -> item.contains("结论")), verdict.toString());
        assertTrue(verdict.reasons().stream().anyMatch(item -> item.contains("补服")), verdict.toString());
    }

    @Test
    @DisplayName("只陈述记录本身是安全的")
    void allowsRecordOnlyAnswer() {
        String reply = "今天应服 7 剂，已确认 0 剂，还没有收到服药确认记录。建议现在给她打个电话确认一下。";
        assertTrue(AnswerSafetyGuard.check(List.of(adherence()), reply).safe());
    }

    @Test
    @DisplayName("有知识条目依据时，科普里的补服建议不算越界")
    void allowsKnowledgeBackedAdvice() {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", "降压药漏服一天怎么办");
        hit.put("content", "发现漏服应尽快补服；接近下一次服药时间不要加倍。");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tier", "precise");
        data.put("hits", List.of(hit));
        Map<String, Object> knowledge = new LinkedHashMap<>();
        knowledge.put("tool", "knowledge.search");
        knowledge.put("data", data);

        String reply = "《降压药漏服一天怎么办》发现漏服应尽快补服，接近下一次服药时间不要加倍。以上为科普，具体请遵医嘱。";
        assertTrue(AnswerSafetyGuard.check(List.of(knowledge), reply).safe());
    }

    @Test
    @DisplayName("仅有 C 级证据时，补服建议必须拦截")
    void blocksAdviceSupportedOnlyByGradeCEvidence() {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", "某条待复核知识");
        hit.put("content", "发现漏服应尽快补服。");
        hit.put("evidenceLevel", "C");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("hits", List.of(hit));
        Map<String, Object> knowledge = new LinkedHashMap<>();
        knowledge.put("tool", "knowledge.search");
        knowledge.put("data", data);

        AnswerSafetyGuard.Verdict verdict = AnswerSafetyGuard.check(
                List.of(knowledge), "发现漏服应尽快补服。");
        assertFalse(verdict.safe());
        assertTrue(verdict.reasons().stream().anyMatch(item -> item.contains("C 级")), verdict.toString());
    }

    @Test
    @DisplayName("A 级证据可以支撑科普里的补服表述")
    void allowsAdviceWithGradeAEvidence() {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", "漏服了怎么办");
        hit.put("content", "间隔较长可按原量补服，接近下次服药时间则跳过。");
        hit.put("evidenceLevel", "A");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("hits", List.of(hit));
        Map<String, Object> knowledge = new LinkedHashMap<>();
        knowledge.put("tool", "knowledge.search");
        knowledge.put("data", data);

        assertTrue(AnswerSafetyGuard.check(List.of(knowledge),
                "《漏服了怎么办》间隔较长可按原量补服，接近下次服药时间则跳过。具体请遵医嘱。").safe());
    }

    @Test
    @DisplayName("没有知识依据的加减停药建议必须拦截")
    void blocksUnsafeAdviceWithoutKnowledge() {
        assertFalse(AnswerSafetyGuard.check(List.of(adherence()), "可以先停两天降压药观察。").safe());
        assertFalse(AnswerSafetyGuard.check(List.of(adherence()), "把剂量加倍，明天再测血压。").safe());
    }

    @Test
    @DisplayName("“未按时服药”和“协助补服”这类软表述也要拦截")
    void blocksSofterAssertionAndAdvice() {
        String reply = "她今天未按时服药。依据显示近1天应服7剂，已确认0剂，疑似漏服7次。"
                + "建议立即提醒并协助补服，避免影响治疗效果。";
        AnswerSafetyGuard.Verdict verdict = AnswerSafetyGuard.check(List.of(adherence()), reply);
        assertFalse(verdict.safe());
        assertTrue(verdict.reasons().stream().anyMatch(item -> item.contains("没吃药")), verdict.toString());
        assertTrue(verdict.reasons().stream().anyMatch(item -> item.contains("补服")), verdict.toString());
    }

    @Test
    @DisplayName("建议咨询医生是否补服属于安全表述")
    void allowsDoctorConsultation() {
        assertTrue(AnswerSafetyGuard.check(List.of(adherence()),
                "还没有收到服药确认记录，是否补服请咨询医生。").safe());
    }

    @Test
    @DisplayName("空答复与“没吃药”的简单断言")
    void boundaries() {
        assertTrue(AnswerSafetyGuard.check(List.of(), "").safe());
        assertFalse(AnswerSafetyGuard.check(List.of(), "她今天没吃药。").safe());
    }

    private static Map<String, Object> adherence() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", 1);
        data.put("due", 7);
        data.put("confirmed", 0);
        data.put("rate", 0.0);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tool", "record.adherence");
        result.put("data", data);
        return result;
    }
}