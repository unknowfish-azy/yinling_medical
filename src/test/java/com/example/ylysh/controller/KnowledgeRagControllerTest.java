package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraphStore;
import com.example.ylysh.service.rag.KnowledgeVectorStore;
import com.example.ylysh.service.rag.RagAnswerService;
import com.example.ylysh.service.rag.RagMetrics;
import com.example.ylysh.service.rag.RagTraceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 问答接口的入参边界：空问题与超长问题必须在入口拦截，不能把无意义查询打到检索与模型。
 */
class KnowledgeRagControllerTest {

    private RagAnswerService ragAnswerService;
    private KnowledgeVectorStore vectorStore;
    private KnowledgeRagController controller;

    @BeforeEach
    void setUp() {
        ragAnswerService = mock(RagAnswerService.class);
        vectorStore = mock(KnowledgeVectorStore.class);
        controller = new KnowledgeRagController(ragAnswerService, vectorStore, new RagMetrics(),
                mock(CareKnowledgeService.class), mock(KnowledgeGraphStore.class), RagTraceStore.noop());
    }

    private static Map<String, Object> body(String question) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("question", question);
        return body;
    }

    @Test
    @DisplayName("空问题：返回参数错误，不触发检索")
    void blankQuestionIsRejected() {
        Result<Map<String, Object>> result = controller.ask(body("   "));

        assertNull(result.getData());
        assertEquals("请输入问题", result.getMessage());
        verify(ragAnswerService, never()).answer(any(), any(), anyLong());
    }

    @Test
    @DisplayName("请求体缺失：按空问题处理，不抛 500")
    void missingBodyIsRejected() {
        Result<Map<String, Object>> result = controller.ask(null);

        assertNull(result.getData());
        assertEquals("请输入问题", result.getMessage());
    }

    @Test
    @DisplayName("超长问题：201 字拒绝，200 字放行（边界值精确）")
    void questionLengthBoundary() {
        String overLimit = "药".repeat(201);
        Result<Map<String, Object>> rejected = controller.ask(body(overLimit));
        assertNull(rejected.getData());
        assertTrue(rejected.getMessage().contains("最长 200 字"), rejected.getMessage());

        String atLimit = "药".repeat(200);
        when(ragAnswerService.answer(any(), any(), any())).thenReturn(
                new RagAnswerService.RagAnswer("按医嘱补服。", "precise", true, true, 12,
                        List.of(Map.of("title", "漏服了怎么办")), 1,
                        List.of(), List.of(), List.of(), Map.of()));

        Result<Map<String, Object>> accepted = controller.ask(body(atLimit));

        assertNotNull(accepted.getData());
        assertEquals("按医嘱补服。", accepted.getData().get("answer"));
        assertEquals(1, accepted.getData().get("chunks"));
    }

    @Test
    @DisplayName("正常问答：响应体包含答案、分类、溯源、耗时与生成方式")
    void askReturnsStructuredAnswer() {
        Map<String, Object> citation = Map.of("title", "漏服了怎么办", "source", "《来源》");
        when(ragAnswerService.answer(any(), any(), any())).thenReturn(
                new RagAnswerService.RagAnswer("按医嘱补服。", "precise", true, true, 12,
                        List.of(citation), 1,
                        List.of(), List.of(), List.of(), Map.of()));

        Map<String, Object> data = controller.ask(body("漏服了怎么办")).getData();

        assertEquals("precise", data.get("tier"));
        assertEquals(true, data.get("grounded"));
        assertEquals(12L, data.get("latencyMs"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> citations = (List<Map<String, Object>>) data.get("citations");
        assertEquals(1, citations.size());
        assertEquals("漏服了怎么办", citations.get(0).get("title"));
    }

    @Test
    @DisplayName("索引重建：报告条数、新算向量、复用数与耗时")
    void rebuildReturnsReport() {
        when(vectorStore.rebuild(any())).thenReturn(
                new KnowledgeVectorStore.BuildReport(180, 12, 168, 350, "embedding-v3", true));
        when(vectorStore.stats()).thenReturn(Map.of("chunks", 180));
        CareKnowledgeService knowledge = mock(CareKnowledgeService.class);
        when(knowledge.library()).thenReturn(List.<KnowledgeChunk>of());

        KnowledgeRagController ctl = new KnowledgeRagController(ragAnswerService, vectorStore,
                new RagMetrics(), knowledge, mock(KnowledgeGraphStore.class), RagTraceStore.noop());

        Map<String, Object> data = ctl.rebuild().getData();

        assertEquals(180, data.get("chunks"));
        assertEquals(12, data.get("embedded"));
        assertEquals(168, data.get("reused"));
        assertEquals(true, data.get("vectorReady"));
    }
}