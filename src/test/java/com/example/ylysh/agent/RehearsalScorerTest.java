package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("照护沟通演练：规则评分稳定、场景要点参与、禁用句式必拦")
class RehearsalScorerTest {

    @Test
    @DisplayName("场景清单非空且带情境、要点与专属检查")
    void scenesReady() {
        List<RehearsalScorer.Scene> scenes = RehearsalScorer.scenes();
        assertTrue(scenes.size() >= 4);
        for (RehearsalScorer.Scene scene : scenes) {
            assertFalse(scene.id().isBlank());
            assertFalse(scene.situation().isBlank());
            assertFalse(scene.sample().isBlank());
            assertFalse(scene.tips().isEmpty());
            assertEquals(2, scene.rules().size());
            assertFalse(scene.sampleWhy().isBlank());
        }
    }

    @Test
    @DisplayName("四个场景的参考说法都能拿满分，场景专属检查不会误伤")
    void everySampleScoresFull() {
        for (RehearsalScorer.Scene scene : RehearsalScorer.scenes()) {
            Map<String, Object> result = RehearsalScorer.grade(scene.id(), scene.sample());
            assertEquals(Boolean.TRUE, result.get("valid"));
            assertEquals(100, result.get("score"), scene.id() + " 实得 " + result.get("score"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> checks = (List<Map<String, Object>>) result.get("checks");
            assertTrue(checks.stream().allMatch(c -> Boolean.TRUE.equals(c.get("passed"))), scene.id());
        }
    }

    @Test
    @DisplayName("「您记得吗」这类反问必被拦，并给出扣分与替代表达建议")
    void bannedPatternBlocked() {
        Map<String, Object> result = RehearsalScorer.grade("medication", "妈，您记得吗？必须按时吃药。");
        int score = (int) result.get("score");
        assertTrue(score < 85, "禁用句式不应得高分，实得 " + score);
        @SuppressWarnings("unchecked")
        List<String> hits = (List<String>) result.get("bannedHits");
        assertTrue(hits.contains("记得吗"));
        assertTrue(hits.contains("必须"));
        assertTrue((int) result.get("penalty") > 0);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) result.get("checks");
        Map<String, Object> banned = checks.stream()
                .filter(c -> "没有说教或吓唬".equals(c.get("label")))
                .findFirst().orElseThrow();
        assertEquals(Boolean.FALSE, banned.get("passed"));
        assertTrue(String.valueOf(banned.get("advice")).contains("记得吗"));
    }

    @Test
    @DisplayName("两条禁用句式最多扣 24 分，分数钳在 0~100")
    void penaltyIsCapped() {
        Map<String, Object> result = RehearsalScorer.grade("medication",
                "妈，你必须记得吗？我们一起吃这一份。");
        assertEquals(24, result.get("penalty"));
        // 禁用句式那条检查必挂（4/5 项过 = 80 分），再扣 24 分
        assertEquals(56, result.get("score"));
    }

    @Test
    @DisplayName("「我先不吃了」不再被当成提议句式")
    void singleWordNotCountedAsProposal() {
        Map<String, Object> result = RehearsalScorer.grade("medication", "妈，我先不吃了。");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) result.get("checks");
        Map<String, Object> proposal = checks.stream()
                .filter(c -> "把要求说成提议".equals(c.get("label")))
                .findFirst().orElseThrow();
        assertEquals(Boolean.FALSE, proposal.get("passed"));
    }

    @Test
    @DisplayName("场景专属检查真的参与评分：少盐场景不认可她的用心就扣分")
    void sceneSpecificRuleApplies() {
        Map<String, Object> result = RehearsalScorer.grade("low-salt", "妈，少放盐，必须放半勺。");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) result.get("checks");
        Map<String, Object> empathy = checks.stream()
                .filter(c -> "先认可她的用心".equals(c.get("label")))
                .findFirst().orElseThrow();
        assertEquals(Boolean.FALSE, empathy.get("passed"));
        assertTrue((int) result.get("score") < 85);
    }

    @Test
    @DisplayName("空答案与未知场景返回业务失败而不是 0 分")
    void invalidInput() {
        Map<String, Object> empty = RehearsalScorer.grade("medication", "  ");
        assertEquals(Boolean.FALSE, empty.get("valid"));
        Map<String, Object> unknown = RehearsalScorer.grade("not-exist", "妈，我们一起吃药。");
        assertEquals(Boolean.FALSE, unknown.get("valid"));
    }

    @Test
    @DisplayName("每个场景自带的参考说法都要拿满分，否则词表和范例句打起来了")
    void samplesAreExemplary() {
        for (RehearsalScorer.Scene scene : RehearsalScorer.scenes()) {
            Map<String, Object> result = RehearsalScorer.grade(scene.id(), scene.sample());
            assertEquals(100, result.get("score"), scene.id() + " 的参考说法没拿满分，检查词表");
        }
    }

    @Test
    @DisplayName("「不一定要」是让步，不算禁用句式")
    void negatedMustIsNotBanned() {
        Map<String, Object> result = RehearsalScorer.grade("blood-pressure",
                "奶奶，您不一定要今天量，咱们坐着歇会儿再量一次，我帮您绑袖带。");
        @SuppressWarnings("unchecked")
        List<String> hits = (List<String>) result.get("bannedHits");
        assertFalse(hits.contains("一定要"));
    }

    @Test
    @DisplayName("超长回答不受理：堆词过检查会让评分失去意义")
    void overlongAnswerRejected() {
        String longAnswer = "妈，我们一起" + "吃药".repeat(120);
        Map<String, Object> result = RehearsalScorer.grade("medication", longAnswer);
        assertEquals(Boolean.FALSE, result.get("valid"));
        assertTrue(String.valueOf(result.get("reason")).contains("200"));
    }

    @Test
    @DisplayName("同一句话两次评分完全一致（可复盘）")
    void deterministic() {
        String answer = "奶奶，我们一起把药分好，您先吃这一份。";
        Map<String, Object> first = RehearsalScorer.grade("medication", answer);
        Map<String, Object> second = RehearsalScorer.grade("medication", answer);
        assertEquals(first.get("score"), second.get("score"));
        assertEquals(first.get("checks"), second.get("checks"));
    }
}
