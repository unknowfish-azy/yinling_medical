package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * token 估算：确定、可离线复现，作为会话压缩的触发依据。
 */
class AgentTokenEstimatorTest {

    @Test
    @DisplayName("100 个汉字估算 67 + 12 = 79")
    void shouldEstimateChinese() {
        assertEquals(79, AgentTokenEstimator.estimate("药".repeat(100)));
    }

    @Test
    @DisplayName("100 个 ASCII 字符估算 25 + 12 = 37")
    void shouldEstimateAscii() {
        assertEquals(37, AgentTokenEstimator.estimate("a".repeat(100)));
    }

    @Test
    @DisplayName("中英混合分段计算，空文本只算结构开销")
    void shouldEstimateMixedAndEmpty() {
        assertEquals(22, AgentTokenEstimator.estimate("药".repeat(10) + "a".repeat(10)));
        assertEquals(AgentTokenEstimator.MESSAGE_OVERHEAD, AgentTokenEstimator.estimate(""));
        assertEquals(AgentTokenEstimator.MESSAGE_OVERHEAD, AgentTokenEstimator.estimate(null));
    }

    @Test
    @DisplayName("单轮与历史估算可加总")
    void shouldEstimateTurnsAndHistory() {
        AgentMemoryStore.Turn turn = new AgentMemoryStore.Turn("药".repeat(15), "a".repeat(8));
        int turnTokens = AgentTokenEstimator.estimate(turn.question())
                + AgentTokenEstimator.estimate(turn.answer());
        assertEquals(turnTokens, AgentTokenEstimator.estimateTurn(turn));

        int history = AgentTokenEstimator.estimateHistory(List.of(turn, turn), "药".repeat(30));
        assertEquals(AgentTokenEstimator.estimate("药".repeat(30)) + turnTokens * 2, history);
        assertTrue(history > 0);
    }
}