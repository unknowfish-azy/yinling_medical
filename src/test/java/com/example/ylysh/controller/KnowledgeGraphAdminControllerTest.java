package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraph;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraphEdge;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraphNode;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraphReviewExporter;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraphStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 图谱运维接口：stats 透传、rebuild 报告字段、query 的种子/边/路径/证据结构，
 * 以及空问题在入口拦截（不触发检索）。
 */
class KnowledgeGraphAdminControllerTest {

    private KnowledgeGraphStore graphStore;
    private GraphRetriever graphRetriever;
    private CareKnowledgeService knowledge;
    private KnowledgeGraphReviewExporter reviewExporter;
    private KnowledgeGraphAdminController controller;

    @BeforeEach
    void setUp() {
        graphStore = mock(KnowledgeGraphStore.class);
        graphRetriever = mock(GraphRetriever.class);
        knowledge = mock(CareKnowledgeService.class);
        reviewExporter = mock(KnowledgeGraphReviewExporter.class);
        controller = new KnowledgeGraphAdminController(graphStore, graphRetriever, knowledge,
                reviewExporter);
    }

    private static KnowledgeChunk chunk(String title, String content) {
        return new KnowledgeChunk(title, title, content, "用药安全", "《指南》", "医学会",
                "2026-01-01", List.of("出血"), "B");
    }

    private static KnowledgeGraph graphWith(KnowledgeChunk chunk, String snippet) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("content", chunk.content());
        props.put("category", chunk.category());
        props.put("source", chunk.source());
        props.put("reviewedAt", chunk.reviewedAt());
        props.put("evidenceLevel", chunk.evidenceLevel());
        KnowledgeGraphNode chunkNode = new KnowledgeGraphNode(
                KnowledgeGraphNode.CHUNK_PREFIX + chunk.key(), KnowledgeGraphNode.TYPE_CHUNK,
                chunk.title(), chunk.category(), List.of(chunk.title()), props, "hash");
        KnowledgeGraphNode entityNode = KnowledgeGraphNode.entity("华法林", "抗凝药",
                List.of("华法林"), Map.of());
        KnowledgeGraphEdge edge = new KnowledgeGraphEdge("entity:华法林",
                KnowledgeGraphNode.CHUNK_PREFIX + chunk.key(), KnowledgeGraphEdge.MENTIONS, 1.0,
                chunk.key(), snippet, 0, snippet.length(), "hash", Map.of());
        return new KnowledgeGraph(List.of(chunkNode, entityNode), List.of(edge));
    }

    private static GraphRetriever.Result resultOf(KnowledgeChunk chunk, String snippet) {
        GraphRetriever.Evidence evidence = new GraphRetriever.Evidence(chunk.key(), chunk.title(),
                snippet, chunk.source(), chunk.issuer(), chunk.reviewedAt(), chunk.evidenceLevel(),
                0, snippet.length());
        GraphRetriever.Step step = new GraphRetriever.Step("entity:华法林",
                KnowledgeGraphEdge.MENTIONS, KnowledgeGraphNode.CHUNK_PREFIX + chunk.key(),
                evidence);
        GraphRetriever.Path path = new GraphRetriever.Path(List.of("华法林"), List.of(step), 0.9, true);
        return new GraphRetriever.Result(
                List.of(new GraphRetriever.Seed("entity:华法林", "华法林", "ENTITY", "华法林", 0.9)),
                List.of(new GraphRetriever.ScoredChunk(chunk, 0.9, 1, List.of(path),
                        List.of("华法林"))),
                List.of(new GraphRetriever.Relation("entity:华法林",
                        KnowledgeGraphEdge.MENTIONS,
                        KnowledgeGraphNode.CHUNK_PREFIX + chunk.key(), 1.0, evidence)),
                List.of(path));
    }

    @Test
    @DisplayName("stats：透传图存储自检数据，并带上 G5 检索期灰度观测")
    void statsDelegatesToStore() {
        when(graphStore.stats()).thenReturn(Map.of("nodes", 120, "edges", 380, "ready", true));
        when(graphRetriever.stats()).thenReturn(Map.of("retrievalGrayPercent", 5,
                "retrievalRequests", 100, "retrievalGrayHits", 5, "retrievalGrayHitRate", 0.05));

        Map<String, Object> data = controller.stats().getData();

        assertEquals(120, data.get("nodes"));
        assertEquals(380, data.get("edges"));
        assertEquals(true, data.get("ready"));
        assertEquals(Map.of("retrievalGrayPercent", 5, "retrievalRequests", 100,
                        "retrievalGrayHits", 5, "retrievalGrayHitRate", 0.05),
                data.get("graphRetrieval"), "检索灰度观测应挂在 graphRetrieval 字段下");
    }

    @Test
    @DisplayName("rebuild：用当前知识库重建并返回节点/边/复用明细")
    void rebuildReturnsReport() {
        when(knowledge.library()).thenReturn(List.of(chunk("抗凝药出血时怎么办",
                "华法林与阿司匹林同服会增加出血风险。")));
        when(graphStore.rebuild(any())).thenReturn(new KnowledgeGraphStore.BuildReport(
                120, 380, 200, 2, 350, false, "增量完成"));

        Map<String, Object> data = controller.rebuild(false).getData();

        assertEquals(120, data.get("nodes"));
        assertEquals(380, data.get("edges"));
        assertEquals(200, data.get("reusedChunks"));
        assertEquals(2, data.get("extractedChunks"));
        assertEquals(350L, data.get("elapsedMs"));
        assertEquals(false, data.get("reused"));
        assertEquals("增量完成", data.get("message"));
    }

    @Test
    @DisplayName("rebuild async：立即返回 taskId，状态查询透传构建结果")
    void asyncRebuildReturnsTaskId() {
        when(knowledge.library()).thenReturn(List.of(chunk("抗凝药出血时怎么办",
                "华法林与阿司匹林同服会增加出血风险。")));
        when(graphStore.rebuildAsync(any())).thenReturn("task-001");

        Map<String, Object> submitted = controller.rebuild(true).getData();
        assertEquals("task-001", submitted.get("taskId"));
        assertEquals("RUNNING", submitted.get("state"));

        when(graphStore.task("task-001")).thenReturn(new KnowledgeGraphStore.RebuildTask(
                "task-001", "DONE", 1000L, 2000L,
                new KnowledgeGraphStore.BuildReport(120, 380, 0, 202, 900, false,
                        "大模型增强开关由关转开，已强制全量重抽"), ""));
        Map<String, Object> state = controller.rebuildTask("task-001").getData();
        assertEquals("DONE", state.get("state"));
        assertEquals(202, state.get("extractedChunks"));
        assertEquals("大模型增强开关由关转开，已强制全量重抽", state.get("message"));
    }

    @Test
    @DisplayName("D14：清理模型增强数据返回清理条数与最新规模")
    void clearLlmDataReturnsRemoved() {
        when(graphStore.clearLlmData()).thenReturn(5);
        when(graphStore.stats()).thenReturn(Map.<String, Object>of("nodes", 100, "edges", 200));

        Map<String, Object> data = controller.clearLlmData().getData();

        assertEquals(5, data.get("removed"));
        assertEquals(100, data.get("nodes"));
        assertEquals(200, data.get("edges"));
    }

    @Test
    @DisplayName("rebuild 任务不存在：返回可读错误，不抛异常")
    void missingRebuildTaskIsRejected() {
        when(graphStore.task("missing")).thenReturn(null);
        Result<Map<String, Object>> result = controller.rebuildTask("missing");
        assertNull(result.getData());
        assertEquals("重建任务不存在或已过期", result.getMessage());
    }

    @Test
    @DisplayName("query 空问题：返回参数错误，不触发图谱检索")
    void blankQueryIsRejected() {
        Result<Map<String, Object>> result = controller.query("  ", 2, 4);

        assertNull(result.getData());
        assertEquals("请输入查询内容", result.getMessage());
        verify(graphRetriever, never()).search(anyString(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("query 正常：种子、关系、路径、命中条目与链路完整性都在响应里")
    void queryReturnsSeedsRelationsAndPaths() {
        KnowledgeChunk chunk = chunk("抗凝药出血时怎么办", "华法林牙龈出血要先观察出血量。");
        String snippet = "华法林牙龈出血要先观察出血量。";
        when(graphRetriever.search("华法林出血", 4, 2))
                .thenReturn(resultOf(chunk, snippet));
        when(graphStore.graph()).thenReturn(graphWith(chunk, snippet));

        Map<String, Object> data = controller.query("华法林出血", 2, 4).getData();

        assertEquals("华法林出血", data.get("question"));
        assertEquals(1.0, data.get("pathCompleteness"));
        assertEquals(1, ((List<?>) data.get("seeds")).size());
        assertEquals(1, ((List<?>) data.get("relations")).size());
        assertEquals(1, ((List<?>) data.get("paths")).size());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> chunks = (List<Map<String, Object>>) data.get("chunks");
        assertEquals(1, chunks.size());
        assertEquals("抗凝药出血时怎么办", chunks.get(0).get("title"));
        assertEquals(Boolean.TRUE, chunks.get(0).get("chunkPresent"), "真实图里能查到该切片节点");
        assertEquals(1, chunks.get(0).get("seedCount"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> paths = (List<Map<String, Object>>) chunks.get(0).get("paths");
        assertFalse(paths.isEmpty());
        assertEquals(Boolean.TRUE, paths.get(0).get("complete"));
        assertTrue(data.get("expandedQuery") instanceof String);
    }

    @Test
    @DisplayName("chunks 接口：只返回命中条目与路径，空问题同样拦截")
    void chunksEndpointReturnsHits() {
        assertNull(controller.chunks(" ", 2, 3).getData());

        KnowledgeChunk chunk = chunk("抗凝药出血时怎么办", "华法林牙龈出血要先观察出血量。");
        String snippet = "华法林牙龈出血要先观察出血量。";
        when(graphRetriever.search("华法林出血", 3, 2)).thenReturn(resultOf(chunk, snippet));
        when(graphStore.graph()).thenReturn(graphWith(chunk, snippet));

        Map<String, Object> data = controller.chunks("华法林出血", 2, 3).getData();

        assertEquals("华法林出血", data.get("question"));
        assertEquals(1.0, data.get("pathCompleteness"));
        assertEquals(1, ((List<?>) data.get("chunks")).size());
    }

    @Test
    @DisplayName("G3 待复核导出：JSON 返回模型边总量与待复核明细")
    @SuppressWarnings("unchecked")
    void reviewEndpointReturnsPendingItems() {
        KnowledgeGraphReviewExporter.ReviewReport report = new KnowledgeGraphReviewExporter.ReviewReport(
                List.of(new KnowledgeGraphReviewExporter.ReviewNode("entity:血压", "血压", "ENTITY",
                        "抗凝药出血时怎么办", "血压升高可能引起头晕。",
                        KnowledgeGraphReviewExporter.REASON_NEEDS_REVIEW)),
                List.of(new KnowledgeGraphReviewExporter.ReviewEdge("entity:华法林",
                        "entity:阿司匹林", KnowledgeGraphEdge.CO_OCCURS, "抗凝药出血时怎么办",
                        "同服增加出血风险。", KnowledgeGraphReviewExporter.REASON_DOWNGRADED)),
                2, 3, 0);
        when(reviewExporter.collect()).thenReturn(report);

        Map<String, Object> data = controller.review().getData();

        assertEquals(2, data.get("llmNodes"));
        assertEquals(3, data.get("llmEdges"));
        assertEquals(1, data.get("pendingNodes"));
        assertEquals(1, data.get("pendingEdges"));
        assertEquals(2, data.get("pendingCount"));
        assertEquals(0, data.get("noEvidenceEdges"));
        assertEquals(1, ((List<?>) data.get("nodes")).size());
        assertEquals(1, ((List<?>) data.get("edges")).size());
    }

    @Test
    @DisplayName("G3 待复核导出：CSV 带下载头与 UTF-8，内容为待复核明细")
    void reviewCsvEndpointReturnsDownload() {
        KnowledgeGraphReviewExporter.ReviewReport report = new KnowledgeGraphReviewExporter.ReviewReport(
                List.of(new KnowledgeGraphReviewExporter.ReviewNode("entity:血压", "血压", "ENTITY",
                        "抗凝药出血时怎么办", "血压升高可能引起头晕。",
                        KnowledgeGraphReviewExporter.REASON_NEEDS_REVIEW)),
                List.of(), 1, 1, 0);
        when(reviewExporter.collect()).thenReturn(report);
        when(reviewExporter.toCsv(report)).thenReturn(
                "﻿类型,主体键,主体名,关系,客体键,切片,证据片段,原因\n"
                        + "待复核节点,entity:血压,血压,,,,,needsReview\n");

        var response = controller.reviewCsv();

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getHeaders().getContentType().toString().contains("text/csv"));
        assertTrue(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)
                .contains("knowledge-graph-review.csv"));
        assertTrue(response.getBody().contains("待复核节点,entity:血压"));
        verify(reviewExporter, times(1)).toCsv(report);
    }

    @Test
    @DisplayName("G5/D1：档位热更新接口校验范围并返回最新观测")
    void updateRetrievalGrayEndpoint() {
        when(graphRetriever.updateRetrievalGray(5)).thenReturn(5);
        when(graphRetriever.stats()).thenReturn(Map.of("retrievalGrayPercent", 5));

        Map<String, Object> data = controller.updateRetrievalGray(5).getData();

        assertEquals(5, data.get("retrievalGrayPercent"));
        verify(graphRetriever, times(1)).updateRetrievalGray(5);
    }

    @Test
    @DisplayName("G5/D1：非法档位返回失败且不落值")
    void updateRetrievalGrayRejectsOutOfRange() {
        when(graphRetriever.updateRetrievalGray(101))
                .thenThrow(new IllegalArgumentException("retrieval-gray-percent 必须在 0–100 之间"));

        Result<Map<String, Object>> response = controller.updateRetrievalGray(101);

        assertNull(response.getData());
        assertEquals(1, response.getCode());
        assertTrue(response.getMessage().contains("0–100"));
    }

    @Test
    @DisplayName("G5/D4：白名单与排除名单接口回显解析后的账号")
    void updateRetrievalAccountLists() {
        when(graphRetriever.updateRetrievalWhitelist("7,8"))
                .thenReturn(java.util.Set.of(7L, 8L));
        when(graphRetriever.updateRetrievalExclude("9"))
                .thenReturn(java.util.Set.of(9L));
        when(graphRetriever.stats()).thenReturn(Map.of());

        assertEquals(Set.of(7L, 8L), Set.copyOf((List<?>) controller.updateRetrievalWhitelist("7,8")
                .getData().get("userIds")), "名单回显应按集合比较，不依赖顺序");
        assertEquals(Set.of(9L), Set.copyOf((List<?>) controller.updateRetrievalExclude("9")
                .getData().get("userIds")));
    }

    @Test
    @DisplayName("G5/D5：清零接口调用重置并返回空观测")
    void resetRetrievalStatsEndpoint() {
        when(graphRetriever.stats()).thenReturn(Map.of(
                "retrievalRequests", 0, "retrievalUsers", 0, "retrievalGrayPercent", 5));

        Map<String, Object> data = controller.resetRetrievalStats().getData();

        assertEquals(0, data.get("retrievalRequests"));
        assertEquals(5, data.get("retrievalGrayPercent"), "清零不应改变档位");
        verify(graphRetriever, times(1)).resetRetrievalStats();
    }
}
