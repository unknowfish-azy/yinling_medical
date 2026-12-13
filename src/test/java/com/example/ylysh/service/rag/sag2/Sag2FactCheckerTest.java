package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.agent.AgentReasoningVerifier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * SAG2 事实一致性校验回归：数字必须有出处，verifier 结论与数字核对共同决定 grounded。
 */
class Sag2FactCheckerTest {

    private final AgentReasoningVerifier verifier = mock(AgentReasoningVerifier.class);
    private final Sag2FactChecker checker = new Sag2FactChecker(verifier);

    private static Sag2Retrieval.Sag2Evidence evidence(String title, String content) {
        return new Sag2Retrieval.Sag2Evidence(
                new Sag2IndexStore.Sag2Hit("k1", title, content, "k1", "care-knowledge", 1.0),
                1.0, 0, 0.9);
    }

    @Test
    @DisplayName("数字与证据一致且 verifier 通过 → grounded")
    void groundedWhenNumbersMatch() {
        Sag2FactChecker.FactReport report = checker.report("压疮怎么护理",
                List.of(evidence("压疮的预防", "每 2 小时翻身一次，使用减压垫。")),
                "每 2 小时翻身一次，使用减压垫。",
                new AgentReasoningVerifier.Verdict(true, List.of(), null));

        assertTrue(report.grounded());
        assertTrue(report.numberGrounded());
    }

    @Test
    @DisplayName("答案数字在证据中无出处 → 不 grounded")
    void notGroundedWhenNumberMissing() {
        Sag2FactChecker.FactReport report = checker.report("压疮怎么护理",
                List.of(evidence("压疮的预防", "每 2 小时翻身一次。")),
                "每 3 小时翻身一次。",
                new AgentReasoningVerifier.Verdict(true, List.of(), null));

        assertFalse(report.grounded());
        assertFalse(report.numberGrounded());
    }

    @Test
    @DisplayName("verifier 判不通过且无改写 → 不 grounded")
    void notGroundedWhenVerifierRejects() {
        Sag2FactChecker.FactReport report = checker.report("压疮怎么护理",
                List.of(evidence("压疮的预防", "每 2 小时翻身一次。")),
                "每 2 小时翻身一次。",
                new AgentReasoningVerifier.Verdict(false, List.of("证据不足"), null));

        assertFalse(report.grounded());
    }

    @Test
    @DisplayName("verifier 给出合规改写 → 采纳改写并判 grounded")
    void revisedDraftIsAccepted() {
        Sag2FactChecker.FactReport report = checker.report("压疮怎么护理",
                List.of(evidence("压疮的预防", "每 2 小时翻身一次。")),
                "每 2 小时翻身一次。",
                new AgentReasoningVerifier.Verdict(false, List.of("可精简"), "每 2 小时翻身一次。"));

        assertTrue(report.grounded());
        assertEquals("每 2 小时翻身一次。", report.revised());
        assertEquals(1, report.evidenceCount());
    }

    @Test
    @DisplayName("verdict 为空时只按数字一致性判定")
    void nullVerdictUsesGroundingOnly() {
        Sag2FactChecker.FactReport report = checker.report("压疮怎么护理",
                List.of(evidence("压疮的预防", "每 2 小时翻身一次。")),
                "每 2 小时翻身一次。",
                null);

        assertTrue(report.grounded());
    }
}
