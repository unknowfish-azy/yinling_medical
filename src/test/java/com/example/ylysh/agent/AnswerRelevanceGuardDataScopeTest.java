package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 非知识类答复的相关性底线：要求做事时不能改答成数据汇报。 */
class AnswerRelevanceGuardDataScopeTest {

    @Test
    @DisplayName("要求新增用药却回报依从率，判为答非所问")
    void actionRequestAnsweredWithMetricsIsOffTopic() {
        AnswerRelevanceGuard.Verdict verdict = AnswerRelevanceGuard.check(
                "帮我新增一条用药计划", List.of(), "近 14 天依从率 0%，共记录 28 剂。");
        assertFalse(verdict.onTopic(), "写操作被答成数据汇报属于答非所问");
    }

    @Test
    @DisplayName("答复里承认了动作状态时放行")
    void actionAcknowledgementPasses() {
        AnswerRelevanceGuard.Verdict verdict = AnswerRelevanceGuard.check(
                "帮我新增一条用药计划", List.of(), "这条提醒还没有创建，需要先确认药品名称和服药时间。");
        assertTrue(verdict.onTopic(), "有处置回执就不是数据汇报");
    }

    @Test
    @DisplayName("查询类问题回报数据不受影响")
    void lookupQuestionWithMetricsPasses() {
        AnswerRelevanceGuard.Verdict verdict = AnswerRelevanceGuard.check(
                "她最近依从率怎么样", List.of(), "近 14 天依从率 0%，共记录 28 剂。");
        assertTrue(verdict.onTopic(), "查询类问题本来就该报数据");
    }

    @Test
    @DisplayName("无工具结果时的拒答与空答复行为不变")
    void refusalAndEmptyStayUnchanged() {
        assertTrue(AnswerRelevanceGuard.check("怎么预防肺部感染", List.of(), "不能回答").onTopic());
        assertFalse(AnswerRelevanceGuard.check("怎么预防肺部感染", List.of(), "").onTopic());
    }
}