package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 照片核验结论句：「没有不一致」不等于「都一致」。
 * <p>
 * 之前的实现只要没有 mismatch/uncertain 就说「照片与计划均一致，可放心确认」，
 * 而照片全都还没核验时同样落进这个分支——等于用「没看过」回答「吃对了吗」。
 */
class AgentToolRegistryPhotoVerdictTest {

    @Test
    @DisplayName("一张都没核验时只说无法判断，不说一致")
    void noVerificationMeansUnknown() {
        String verdict = AgentToolRegistry.photoVerdict(0, 5);
        assertTrue(verdict.contains("无法判断"), verdict);
        assertFalse(verdict.contains("一致"), "没有核验结论时不能出现「一致」：" + verdict);
    }

    @Test
    @DisplayName("部分未核验时不得认定整段时间都吃对了")
    void partialVerificationKeepsReservation() {
        String verdict = AgentToolRegistry.photoVerdict(3, 2);
        assertTrue(verdict.contains("还有 2 张没有核验结论"), verdict);
        assertTrue(verdict.contains("不能据此认定"), "部分未核验时必须留出余地：" + verdict);
    }

    @Test
    @DisplayName("全部核验且一致时也要说明照片只是辅助证据")
    void allVerifiedStillCallsEvidenceAuxiliary() {
        String verdict = AgentToolRegistry.photoVerdict(4, 0);
        assertTrue(verdict.contains("一致"), verdict);
        assertTrue(verdict.contains("辅助证据"), "照片不得当作服药结论的唯一依据：" + verdict);
        assertFalse(verdict.contains("可放心确认"), "不得替家属下确认结论：" + verdict);
    }
}
