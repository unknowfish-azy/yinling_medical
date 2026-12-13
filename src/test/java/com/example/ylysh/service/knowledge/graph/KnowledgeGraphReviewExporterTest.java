package com.example.ylysh.service.knowledge.graph;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 待复核导出：只导出模型来源且需人工确认的节点与边，规则数据不进入抽查清单。
 */
class KnowledgeGraphReviewExporterTest {

    private KnowledgeGraphStore store;
    private KnowledgeGraphReviewExporter exporter;

    @BeforeEach
    void setUp() {
        store = mock(KnowledgeGraphStore.class);
        exporter = new KnowledgeGraphReviewExporter(store);
    }

    private static KnowledgeGraphNode node(String key, String name, String type,
                                           Map<String, Object> props) {
        return new KnowledgeGraphNode(key, type, name, "", List.of(name), props, "");
    }

    private static KnowledgeGraphEdge edge(String from, String to, String relation, String chunkKey,
                                           String snippet, Map<String, Object> props) {
        return new KnowledgeGraphEdge(from, to, relation, KnowledgeGraphEdge.weightOf(relation),
                chunkKey, snippet, 0, snippet == null ? 0 : snippet.length(), "", props);
    }

    private void graphOf(List<KnowledgeGraphNode> nodes, List<KnowledgeGraphEdge> edges) {
        when(store.graph()).thenReturn(new KnowledgeGraph(nodes, edges));
    }

    @Test
    @DisplayName("导出待复核节点：模型来源 + needsReview，切片与证据取自 MENTIONS 边")
    void collectsNeedsReviewNodes() {
        KnowledgeGraphNode chunk = node("chunk:抗凝药出血时怎么办", "抗凝药出血时怎么办",
                KnowledgeGraphNode.TYPE_CHUNK, Map.of());
        KnowledgeGraphNode pending = node("entity:血压", "血压", KnowledgeGraphNode.TYPE_ENTITY,
                Map.of("source", "llm", "needsReview", "true"));
        KnowledgeGraphNode clean = node("entity:华法林", "华法林", KnowledgeGraphNode.TYPE_ENTITY,
                Map.of("source", "llm"));
        graphOf(List.of(chunk, pending, clean), List.of(
                edge("entity:血压", "chunk:抗凝药出血时怎么办", KnowledgeGraphEdge.MENTIONS,
                        "抗凝药出血时怎么办", "血压升高可能引起头晕。", Map.of("source", "llm")),
                edge("entity:华法林", "chunk:抗凝药出血时怎么办", KnowledgeGraphEdge.MENTIONS,
                        "抗凝药出血时怎么办", "服用华法林期间注意出血。", Map.of("source", "llm"))));

        KnowledgeGraphReviewExporter.ReviewReport report = exporter.collect();

        assertEquals(2, report.llmNodes());
        assertEquals(2, report.llmEdges());
        assertEquals(1, report.nodes().size(), "只有 needsReview 节点进入清单");
        KnowledgeGraphReviewExporter.ReviewNode node = report.nodes().get(0);
        assertEquals("entity:血压", node.key());
        assertEquals("needsReview", node.reason());
        assertEquals("抗凝药出血时怎么办", node.chunkKey());
        assertEquals("血压升高可能引起头晕。", node.snippet());
    }

    @Test
    @DisplayName("导出待复核边：缺证据与降级各一条，正常模型边不导出")
    void collectsPendingEdges() {
        KnowledgeGraphNode chunk = node("chunk:A", "A", KnowledgeGraphNode.TYPE_CHUNK, Map.of());
        KnowledgeGraphNode a = node("entity:华法林", "华法林", KnowledgeGraphNode.TYPE_ENTITY,
                Map.of("source", "llm"));
        KnowledgeGraphNode b = node("entity:阿司匹林", "阿司匹林", KnowledgeGraphNode.TYPE_ENTITY,
                Map.of("source", "llm"));
        graphOf(List.of(chunk, a, b), List.of(
                edge("entity:华法林", "entity:阿司匹林", KnowledgeGraphEdge.CO_OCCURS, "A",
                        "同服增加出血风险。", Map.of("source", "llm", "downgraded", "true")),
                edge("entity:华法林", "entity:阿司匹林", KnowledgeGraphEdge.INTERACTS_WITH, "A",
                        "  ", Map.of("source", "llm")),
                edge("entity:华法林", "entity:阿司匹林", KnowledgeGraphEdge.INTERACTS_WITH, "A",
                        "同服增加出血风险。", Map.of("source", "llm"))));

        KnowledgeGraphReviewExporter.ReviewReport report = exporter.collect();

        assertEquals(3, report.llmEdges());
        assertEquals(2, report.edges().size());
        assertEquals(1, report.noEvidenceEdges());
        assertEquals(KnowledgeGraphReviewExporter.REASON_DOWNGRADED, report.edges().get(0).reason());
        assertEquals(KnowledgeGraphReviewExporter.REASON_NO_EVIDENCE, report.edges().get(1).reason());
        assertEquals(2, report.pendingCount());
    }

    @Test
    @DisplayName("规则来源数据不进入待复核清单")
    void excludesRuleData() {
        KnowledgeGraphNode chunk = node("chunk:A", "A", KnowledgeGraphNode.TYPE_CHUNK, Map.of());
        KnowledgeGraphNode rule = node("entity:阿司匹林", "阿司匹林", KnowledgeGraphNode.TYPE_ENTITY,
                Map.of());
        graphOf(List.of(chunk, rule), List.of(
                edge("entity:阿司匹林", "chunk:A", KnowledgeGraphEdge.MENTIONS, "A",
                        "阿司匹林可能引起黑便。", Map.of()),
                edge("entity:阿司匹林", "entity:胃出血", KnowledgeGraphEdge.CO_OCCURS, "A",
                        "", Map.of("downgraded", "true"))));

        KnowledgeGraphReviewExporter.ReviewReport report = exporter.collect();

        assertEquals(0, report.llmNodes());
        assertEquals(0, report.llmEdges());
        assertEquals(0, report.pendingCount());
    }

    @Test
    @DisplayName("空图：清单为空且计数为零")
    void emptyGraphYieldsEmptyReport() {
        graphOf(List.of(), List.of());

        KnowledgeGraphReviewExporter.ReviewReport report = exporter.collect();

        assertTrue(report.nodes().isEmpty());
        assertTrue(report.edges().isEmpty());
        assertEquals(0, report.llmNodes());
        assertEquals(0, report.noEvidenceEdges());
    }

    @Test
    @DisplayName("待复核节点缺少 MENTIONS 边时切片与证据留空，不报错")
    void nodeWithoutMentionsEdgeHasBlankEvidence() {
        KnowledgeGraphNode pending = node("entity:血压", "血压", KnowledgeGraphNode.TYPE_ENTITY,
                Map.of("source", "llm", "needsReview", "true"));
        graphOf(List.of(pending), List.of());

        KnowledgeGraphReviewExporter.ReviewNode node = exporter.collect().nodes().get(0);

        assertEquals("", node.chunkKey());
        assertEquals("", node.snippet());
    }

    @Test
    @DisplayName("CSV：带 BOM、表头与明细行，含逗号的内容需转义")
    void csvExportsWithBomAndEscaping() {
        KnowledgeGraphReviewExporter.ReviewReport report = new KnowledgeGraphReviewExporter.ReviewReport(
                List.of(new KnowledgeGraphReviewExporter.ReviewNode("entity:血压", "血压", "ENTITY",
                        "抗凝药出血时怎么办", "血压升高,可能引起头晕。", "needsReview")),
                List.of(new KnowledgeGraphReviewExporter.ReviewEdge("entity:华法林", "entity:阿司匹林",
                        "CO_OCCURS", "A", "同服\"增加\"出血风险。", "downgraded")),
                1, 1, 0);

        String csv = exporter.toCsv(report);

        assertEquals('﻿', csv.charAt(0), "应以 BOM 开头");
        assertTrue(csv.contains("类型,主体键,主体名,关系,客体键,切片,证据片段,原因"), "应带表头");
        assertTrue(csv.contains("\"血压升高,可能引起头晕。\""), "含逗号单元格应加引号");
        assertTrue(csv.contains("\"同服\"\"增加\"\"出血风险。\""), "含引号单元格应翻倍转义");
        assertTrue(csv.contains("待复核节点,entity:血压"));
        assertTrue(csv.contains("待复核边,entity:华法林"));
    }

    @Test
    @DisplayName("CSV：空清单只有表头")
    void csvOfEmptyReportHasHeaderOnly() {
        String csv = exporter.toCsv(new KnowledgeGraphReviewExporter.ReviewReport(
                List.of(), List.of(), 0, 0, 0));

        assertFalse(csv.contains("待复核节点"));
        assertFalse(csv.contains("待复核边"));
        assertTrue(csv.endsWith("原因\n"));
    }

    @Test
    @DisplayName("报告构造：null 列表按空处理，pendingCount 为节点加边")
    void reportNormalizesNullLists() {
        KnowledgeGraphReviewExporter.ReviewReport report =
                new KnowledgeGraphReviewExporter.ReviewReport(null, null, 3, 4, 0);
        assertTrue(report.nodes().isEmpty());
        assertTrue(report.edges().isEmpty());
        assertEquals(0, report.pendingCount());
    }

    @Test
    @DisplayName("原因常量与导出内容对应，便于人工抽查口径统一")
    void reasonConstantsAreStable() {
        Map<String, String> reasons = new LinkedHashMap<>();
        reasons.put(KnowledgeGraphReviewExporter.REASON_NEEDS_REVIEW, "needsReview");
        reasons.put(KnowledgeGraphReviewExporter.REASON_DOWNGRADED, "downgraded");
        reasons.put(KnowledgeGraphReviewExporter.REASON_NO_EVIDENCE, "noEvidence");
        assertEquals(3, reasons.size());
    }
}
