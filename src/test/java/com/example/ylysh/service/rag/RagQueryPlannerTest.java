package com.example.ylysh.service.rag;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 检索规划口径：模型 JSON 正常/畸形/异常回退、寒暄跳过、医疗实体覆盖模型跳过、
 * 改写去重与上限。规划器是「模型自主检索」的入口，任一路径都不能把问答主链路带崩。
 */
class RagQueryPlannerTest {

    private LlmClientService llmClient;
    private CareKnowledgeService knowledge;
    private RagQueryPlanner planner;

    @BeforeEach
    void setUp() throws Exception {
        llmClient = mock(LlmClientService.class);
        knowledge = mock(CareKnowledgeService.class);
        String json = """
                {"version":"test-1","entities":[
                  {"name":"华法林","aliases":["华法令"],"category":"抗凝药","weight":18}
                ]}
                """;
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(new ObjectMapper().readTree(json));
        when(knowledge.lexiconSnapshot()).thenReturn(lexicon);
        planner = new RagQueryPlanner(llmClient, knowledge);
    }

    private void modelAvailable(String reply) {
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble(), anyBoolean()))
                .thenReturn(new LlmClientService.ChatResult(reply, List.of(), 0, 0, 10, "stop", null));
    }

    @Test
    @DisplayName("模型 JSON：原问题排第一，改写词去重且最多 3 条")
    void llmJsonIsParsedAndDeduplicated() {
        modelAvailable("""
                {"retrieve":true,"reason":"需要查用药资料",
                 "queries":["华法林牙龈出血怎么办","华法林牙龈出血怎么办","抗凝药出血处理","第三个改写"],
                 "entities":["华法林"]}
                """);

        RagQueryPlanner.Plan plan = planner.plan("华法林牙龈出血怎么办");

        assertTrue(plan.retrieve());
        assertEquals("llm", plan.source());
        assertTrue(plan.queries().size() <= 3, "改写词最多 3 条：" + plan.queries());
        assertEquals("华法林牙龈出血怎么办", plan.queries().get(0), "原问题永远排第一");
        long distinct = plan.queries().stream().distinct().count();
        assertEquals(plan.queries().size(), distinct, "改写词必须去重");
        assertTrue(plan.entityHints().contains("华法林"));
    }

    @Test
    @DisplayName("模型输出畸形 JSON：规则兜底，仍执行检索")
    void malformedJsonFallsBackToRule() {
        modelAvailable("抱歉，我无法判断。");

        RagQueryPlanner.Plan plan = planner.plan("华法林牙龈出血怎么办");

        assertTrue(plan.retrieve());
        assertEquals("rule", plan.source());
        assertFalse(plan.queries().isEmpty());
    }

    @Test
    @DisplayName("模型调用异常：规则兜底，不抛异常")
    void modelFailureFallsBackToRule() {
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble(), anyBoolean()))
                .thenThrow(new RuntimeException("Read timed out"));

        RagQueryPlanner.Plan plan = planner.plan("二甲双胍要不要查肾功能");

        assertTrue(plan.retrieve());
        assertEquals("rule", plan.source());
    }

    @Test
    @DisplayName("寒暄跳过：你好/谢谢不检索，也不调用模型")
    void greetingSkipsRetrieval() {
        RagQueryPlanner.Plan plan = planner.plan("你好");

        assertFalse(plan.retrieve());
        assertEquals("rule", plan.source());
        verify(llmClient, never()).chat(anyList(), anyList(), anyDouble(), anyBoolean());
    }

    @Test
    @DisplayName("医疗实体覆盖：模型判跳过但问题命中词表实体时强制检索")
    void lexiconHitOverridesModelSkip() {
        modelAvailable("{\"retrieve\":false,\"reason\":\"不像医疗问题\",\"queries\":[],\"entities\":[]}");

        RagQueryPlanner.Plan plan = planner.plan("华法林还能吃吗");

        assertTrue(plan.retrieve(), "命中医疗实体不能按闲聊跳过");
        assertEquals("rule", plan.source());
        assertEquals("华法林还能吃吗", plan.queries().get(0));
    }

    @Test
    @DisplayName("短闲聊无实体：长度不足且未命中关键词时跳过")
    void shortChatSkips() {
        when(llmClient.isAvailable()).thenReturn(false);

        RagQueryPlanner.Plan plan = planner.plan("哈哈");

        assertFalse(plan.retrieve());
    }

    @Test
    @DisplayName("关闭态：disabled() 永远检索原问题，source=fallback")
    void disabledAlwaysRetrieves() {
        RagQueryPlanner.Plan plan = RagQueryPlanner.disabled().plan("今天怎么样");

        assertTrue(plan.retrieve());
        assertEquals("fallback", plan.source());
        assertEquals(List.of("今天怎么样"), plan.queries());
    }

    @Test
    @DisplayName("词表不可用：异常不冒泡，退化为长度规则")
    void lexiconFailureIsTolerated() {
        when(knowledge.lexiconSnapshot()).thenThrow(new IllegalStateException("lexicon broken"));
        when(llmClient.isAvailable()).thenReturn(false);

        RagQueryPlanner.Plan plan = planner.plan("漏服了怎么办");

        assertNotNull(plan);
        assertTrue(plan.retrieve(), "长度 ≥4 的问题仍应检索");
    }

    @Test
    @DisplayName("空问题：直接跳过，不制造检索")
    void blankQuestionSkips() {
        RagQueryPlanner.Plan plan = planner.plan("   ");

        assertFalse(plan.retrieve());
        assertTrue(plan.queries().isEmpty());
    }
}
