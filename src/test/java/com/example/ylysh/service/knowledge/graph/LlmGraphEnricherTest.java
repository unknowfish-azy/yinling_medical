package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 单元测试：实体归一化（停用词/别名/短名/证据校验）、关系类型识别与降级、
 * 超限与异常降级。
 */
class LlmGraphEnricherTest {

    private static final String CONTENT =
            "老人服用华法林期间牙龈出血，与阿司匹林同服会增加出血风险。医生建议先停药。";

    private LlmClientService llmClient;
    private KnowledgeLexicon lexicon;
    private LlmGraphEnricher enricher;

    @BeforeEach
    void setUp() {
        llmClient = mock(LlmClientService.class);
        lexicon = mock(KnowledgeLexicon.class);
        when(llmClient.isAvailable()).thenReturn(true);
        when(lexicon.entities()).thenReturn(List.of(
                new KnowledgeLexicon.EntityRule("阿司匹林", List.of("阿司匹林", "拜阿司匹灵"), 18,
                        "抗血小板药", "用药", Map.of(), List.of()),
                new KnowledgeLexicon.EntityRule("高血压", List.of("高血压", "血压高"), 16,
                        "慢病", "监测", Map.of(), List.of())));
        enricher = new LlmGraphEnricher(llmClient, new ObjectMapper());
        ReflectionTestUtils.setField(enricher, "enabled", true);
    }

    private KnowledgeChunk chunk() {
        return new KnowledgeChunk("抗凝药出血时怎么办", "抗凝药出血时怎么办",
                CONTENT, "用药安全", "《抗凝指南》", "中华医学会", "2026-01-01",
                List.of("出血"), "B");
    }

    private void reply(String json) {
        LlmClientService.ChatResult result =
                new LlmClientService.ChatResult(json, List.of(), 0, 0, 10, "stop", null);
        org.mockito.Mockito.doReturn(result).when(llmClient)
                .chat(anyList(), anyList(), anyDouble(), anyBoolean());
    }

    private void failWith(Throwable throwable) {
        org.mockito.Mockito.doThrow(throwable).when(llmClient)
                .chat(anyList(), anyList(), anyDouble(), anyBoolean());
    }

    private List<KnowledgeGraphEdge> relationEdges(KnowledgeGraphExtractor.Extraction result) {
        return result.edges().stream()
                .filter(e -> !KnowledgeGraphEdge.MENTIONS.equals(e.relation()))
                .collect(Collectors.toList());
    }

    @Test
    void normalizesAliasMapsToCanonicalAndFlagsReviewCandidates() {
        reply("""
                {
                  "entities": [
                    {"name": "拜阿司匹灵", "type": "ENTITY", "evidence": "与阿司匹林同服会增加出血风险"},
                    {"name": "血压", "type": "ENTITY", "evidence": "老人服用华法林期间牙龈出血"},
                    {"name": "华法林", "type": "ENTITY", "evidence": "老人服用华法林期间牙龈出血"}
                  ],
                  "relations": []
                }
                """);

        KnowledgeGraphExtractor.Extraction result = enricher.enrich(chunk(), lexicon);

        assertEquals(List.of("entity:阿司匹林", "entity:血压", "entity:华法林"),
                result.nodes().stream().map(KnowledgeGraphNode::key).toList());
        // 模型把「拜阿司匹灵」标成 ENTITY，归一化回链后节点名与类型由词表决定
        KnowledgeGraphNode aspirin = result.nodes().get(0);
        assertEquals("阿司匹林", aspirin.name());
        assertEquals(KnowledgeGraphNode.TYPE_ENTITY, aspirin.type());
        assertEquals("llm", aspirin.props().get("source"));
        // 「血压」无精确规则，别名「血压高」包含它 → 标记待人工复核
        assertEquals("true", result.nodes().get(1).props().get("needsReview"));
        // 「华法林」无任何规则/别名 → 直接采用，不标记复核
        assertNull(result.nodes().get(2).props().get("needsReview"));
        assertEquals(3, result.edges().size());
        assertTrue(result.edges().stream()
                .allMatch(e -> KnowledgeGraphEdge.MENTIONS.equals(e.relation())));
    }

    @Test
    void downgradesUnsupportedInteractionWithoutSameSentenceCue() {
        reply("""
                {
                  "entities": [
                    {"name": "华法林", "type": "ENTITY", "evidence": "老人服用华法林期间牙龈出血"},
                    {"name": "阿司匹林", "type": "ENTITY", "evidence": "与阿司匹林同服会增加出血风险"}
                  ],
                  "relations": [
                    {"from": "华法林", "to": "阿司匹林", "relation": "INTERACTS_WITH",
                     "evidence": "老人服用华法林期间牙龈出血"}
                  ]
                }
                """);

        KnowledgeGraphExtractor.Extraction result = enricher.enrich(chunk(), lexicon);

        List<KnowledgeGraphEdge> relations = relationEdges(result);
        assertEquals(1, relations.size());
        assertEquals(KnowledgeGraphEdge.CO_OCCURS, relations.get(0).relation());
        assertEquals("true", relations.get(0).props().get("downgraded"));
    }

    @Test
    void keepsInteractionWhenCuePresentOrStrictCheckDisabled() {
        reply("""
                {
                  "entities": [
                    {"name": "华法林", "type": "ENTITY", "evidence": "老人服用华法林期间牙龈出血"},
                    {"name": "阿司匹林", "type": "ENTITY", "evidence": "与阿司匹林同服会增加出血风险"}
                  ],
                  "relations": [
                    {"from": "华法林", "to": "阿司匹林", "relation": "INTERACTS_WITH",
                     "evidence": "与阿司匹林同服会增加出血风险"}
                  ]
                }
                """);
        assertEquals(KnowledgeGraphEdge.INTERACTS_WITH, relationEdges(enricher.enrich(chunk(), lexicon))
                .get(0).relation());

        ReflectionTestUtils.setField(enricher, "strictRelation", false);
        reply("""
                {
                  "entities": [
                    {"name": "华法林", "type": "ENTITY", "evidence": "老人服用华法林期间牙龈出血"},
                    {"name": "阿司匹林", "type": "ENTITY", "evidence": "与阿司匹林同服会增加出血风险"}
                  ],
                  "relations": [
                    {"from": "华法林", "to": "阿司匹林", "relation": "INTERACTS_WITH",
                     "evidence": "老人服用华法林期间牙龈出血"}
                  ]
                }
                """);
        KnowledgeGraphEdge kept = relationEdges(enricher.enrich(chunk(), lexicon)).get(0);
        assertEquals(KnowledgeGraphEdge.INTERACTS_WITH, kept.relation());
        assertNull(kept.props().get("downgraded"));
    }

    @Test
    void filtersInvalidEntitiesAndAppliesExtraStopWords() {
        ReflectionTestUtils.setField(enricher, "extraStopWords", "阿司匹林，，华法林");
        reply("""
                {
                  "entities": [
                    {"name": "医", "type": "ENTITY", "evidence": "医生建议先停药"},
                    {"name": "医生", "type": "ENTITY", "evidence": "医生建议先停药"},
                    {"name": "华法林", "type": "ENTITY", "evidence": "老人服用华法林期间牙龈出血"},
                    {"name": "阿司匹林", "type": "ENTITY", "evidence": "与阿司匹林同服会增加出血风险"},
                    {"name": "未知实体", "type": "ENTITY", "evidence": "这句话不在原文里"},
                    {"name": "空证据", "type": "ENTITY"},
                    {"name": "有效概念", "type": "CONCEPT", "evidence": "医生建议先停药"}
                  ],
                  "relations": []
                }
                """);

        KnowledgeGraphExtractor.Extraction result = enricher.enrich(chunk(), lexicon);

        assertEquals(List.of("concept:有效概念"),
                result.nodes().stream().map(KnowledgeGraphNode::key).toList());
        assertEquals(KnowledgeGraphNode.TYPE_CONCEPT, result.nodes().get(0).type());
    }

    @Test
    void enforcesEntityAndRelationLimits() {
        StringBuilder entities = new StringBuilder();
        for (int i = 0; i < 9; i++) {
            if (i > 0) {
                entities.append(',');
            }
            entities.append("{\"name\":\"概念").append(i)
                    .append("\",\"type\":\"CONCEPT\",\"evidence\":\"医生建议先停药\"}");
        }
        StringBuilder relations = new StringBuilder();
        for (int i = 0; i < 13; i++) {
            if (i > 0) {
                relations.append(',');
            }
            relations.append("{\"from\":\"概念0\",\"to\":\"概念1\",\"relation\":\"CO_OCCURS\",")
                    .append("\"evidence\":\"医生建议先停药\"}");
        }
        reply("{\"entities\":[" + entities + "],\"relations\":[" + relations + "]}");

        KnowledgeGraphExtractor.Extraction result = enricher.enrich(chunk(), lexicon);

        assertEquals(8, result.nodes().size());
        assertEquals(12, relationEdges(result).size());
    }

    @Test
    void skipsInvalidRelations() {
        reply("""
                {
                  "entities": [
                    {"name": "华法林", "type": "ENTITY", "evidence": "老人服用华法林期间牙龈出血"},
                    {"name": "阿司匹林", "type": "ENTITY", "evidence": "与阿司匹林同服会增加出血风险"}
                  ],
                  "relations": [
                    {"from": "不存在", "to": "阿司匹林", "relation": "CO_OCCURS", "evidence": "与阿司匹林同服会增加出血风险"},
                    {"from": "华法林", "to": "不存在", "relation": "CO_OCCURS", "evidence": "与阿司匹林同服会增加出血风险"},
                    {"from": "华法林", "to": "华法林", "relation": "CO_OCCURS", "evidence": "老人服用华法林期间牙龈出血"},
                    {"from": "华法林", "to": "阿司匹林", "relation": "CO_OCCURS", "evidence": ""},
                    {"from": "华法林", "to": "阿司匹林", "relation": "CO_OCCURS", "evidence": "不存在句子"},
                    {"from": "华法林", "to": "阿司匹林", "relation": "CO_OCCURS", "evidence": "与阿司匹林同服会增加出血风险"}
                  ]
                }
                """);

        assertEquals(1, relationEdges(enricher.enrich(chunk(), lexicon)).size());
    }

    @Test
    void preservesNonInteractionRelationTypes() {
        reply("""
                {
                  "entities": [
                    {"name": "华法林", "type": "ENTITY", "evidence": "老人服用华法林期间牙龈出血"},
                    {"name": "阿司匹林", "type": "ENTITY", "evidence": "与阿司匹林同服会增加出血风险"}
                  ],
                  "relations": [
                    {"from": "华法林", "to": "阿司匹林", "relation": "CAUSES",
                     "evidence": "与阿司匹林同服会增加出血风险"},
                    {"from": "华法林", "to": "阿司匹林", "relation": "OTHER",
                     "evidence": "与阿司匹林同服会增加出血风险"}
                  ]
                }
                """);

        // 模型只被允许声明「相互作用」；其余关系一律按共现处理
        assertEquals(2, relationEdges(enricher.enrich(chunk(), lexicon)).size());
        assertTrue(relationEdges(enricher.enrich(chunk(), lexicon)).stream()
                .allMatch(e -> KnowledgeGraphEdge.CO_OCCURS.equals(e.relation())));
    }

    @Test
    void modelUnknownTypeDefaultsToEntity() {
        reply("""
                {
                  "entities": [
                    {"name": "华法林", "type": "UNKNOWN", "evidence": "老人服用华法林期间牙龈出血"}
                  ],
                  "relations": []
                }
                """);

        assertEquals(KnowledgeGraphNode.TYPE_ENTITY,
                enricher.enrich(chunk(), lexicon).nodes().get(0).type());
    }

    @Test
    void skipsWhenDisabledNullOrEmptyOrShortContent() {
        ReflectionTestUtils.setField(enricher, "enabled", false);
        assertTrue(enricher.enrich(chunk(), lexicon).nodes().isEmpty());
        assertTrue(enricher.enrich(null, lexicon).nodes().isEmpty());

        ReflectionTestUtils.setField(enricher, "enabled", true);
        KnowledgeChunk shortChunk = new KnowledgeChunk("标题", "标题", "太短", "类别", "来源",
                "作者", "2026-01-01", List.of(), "B");
        assertTrue(enricher.enrich(shortChunk, lexicon).nodes().isEmpty());

        KnowledgeChunk nullContent = new KnowledgeChunk("标题", "标题", null, "类别", "来源",
                "作者", "2026-01-01", List.of(), "B");
        assertTrue(enricher.enrich(nullContent, lexicon).nodes().isEmpty());
    }

    @Test
    void availableFalseWhenModelProbeThrows() {
        when(llmClient.isAvailable()).thenThrow(new RuntimeException("probe failed"));
        assertFalse(enricher.available());
    }

    @Test
    void modelFailureDegradesToEmpty() {
        failWith(new RuntimeException("timeout"));
        assertTrue(enricher.enrich(chunk(), lexicon).nodes().isEmpty());

        reply("这不是 JSON");
        assertTrue(enricher.enrich(chunk(), lexicon).nodes().isEmpty());

        reply("{\"entities\":[],\"relations\":[]}");
        KnowledgeGraphExtractor.Extraction empty = enricher.enrich(chunk(), lexicon);
        assertTrue(empty.nodes().isEmpty());
        assertTrue(empty.edges().isEmpty());
        assertTrue(empty.chunks().isEmpty());

        reply(null);
        assertTrue(enricher.enrich(chunk(), lexicon).nodes().isEmpty());
    }

    @Test
    void nullExtraStopWordsUsesDefaults() {
        ReflectionTestUtils.setField(enricher, "extraStopWords", null);
        reply("""
                {
                  "entities": [
                    {"name": "华法林", "type": "ENTITY", "evidence": "老人服用华法林期间牙龈出血"}
                  ],
                  "relations": []
                }
                """);

        assertEquals(List.of("entity:华法林"),
                enricher.enrich(chunk(), lexicon).nodes().stream()
                        .map(KnowledgeGraphNode::key).toList());
    }

    @Test
    void flagsReviewWhenNameContainsAlias() {
        KnowledgeLexicon aliasLexicon = mock(KnowledgeLexicon.class);
        when(aliasLexicon.entities()).thenReturn(List.of(
                new KnowledgeLexicon.EntityRule("血压", List.of("压高"), 1,
                        "类型", "类别", Map.of(), List.of())));
        reply("""
                {
                  "entities": [
                    {"name": "血压高", "type": "ENTITY", "evidence": "医生建议先停药"}
                  ],
                  "relations": []
                }
                """);

        KnowledgeGraphExtractor.Extraction result = enricher.enrich(chunk(), aliasLexicon);

        assertEquals(List.of("entity:血压高"),
                result.nodes().stream().map(KnowledgeGraphNode::key).toList());
        assertEquals("true", result.nodes().get(0).props().get("needsReview"));
    }

    @Test
    void nullLexiconIsTolerated() {
        reply("""
                {
                  "entities": [
                    {"name": "华法林", "type": "ENTITY", "evidence": "老人服用华法林期间牙龈出血"}
                  ],
                  "relations": []
                }
                """);

        KnowledgeGraphExtractor.Extraction result = enricher.enrich(chunk(), null);

        assertEquals(List.of("entity:华法林"),
                result.nodes().stream().map(KnowledgeGraphNode::key).toList());
        assertNull(result.nodes().get(0).props().get("needsReview"));
    }

    @Test
    void ignoresNullAndShortAliases() {
        KnowledgeLexicon shortLexicon = mock(KnowledgeLexicon.class);
        when(shortLexicon.entities()).thenReturn(List.of(
                new KnowledgeLexicon.EntityRule("测试", Arrays.asList(null, "血"), 1,
                        "类型", "类别", Map.of(), List.of())));
        reply("""
                {
                  "entities": [
                    {"name": "测试", "type": "ENTITY", "evidence": "医生建议先停药"}
                  ],
                  "relations": []
                }
                """);

        assertEquals(List.of("entity:测试"),
                enricher.enrich(chunk(), shortLexicon).nodes().stream()
                        .map(KnowledgeGraphNode::key).toList());
    }

    @Test
    void shortRuleNameDoesNotTriggerReview() {
        KnowledgeLexicon shortLexicon = mock(KnowledgeLexicon.class);
        when(shortLexicon.entities()).thenReturn(List.of(
                new KnowledgeLexicon.EntityRule("血", List.of("型"), 1,
                        "类型", "类别", Map.of(), List.of())));
        reply("""
                {
                  "entities": [
                    {"name": "血压", "type": "ENTITY", "evidence": "医生建议先停药"}
                  ],
                  "relations": []
                }
                """);

        KnowledgeGraphExtractor.Extraction result = enricher.enrich(chunk(), shortLexicon);

        assertEquals(List.of("entity:血压"),
                result.nodes().stream().map(KnowledgeGraphNode::key).toList());
        assertNull(result.nodes().get(0).props().get("needsReview"));
    }

    @Test
    void normalizeHandlesNullAndWhitespace() {
        assertEquals("", LlmGraphEnricher.normalize(null));
        assertEquals("abc-123", LlmGraphEnricher.normalize(" abc-123 "));
    }

    @Test
    @DisplayName("G4 成本观测：增强结果带回 token、耗时与估算成本")
    void enrichWithUsageReturnsUsage() {
        String json = "{\"entities\":[{\"name\":\"华法林\",\"type\":\"ENTITY\","
                + "\"evidence\":\"老人服用华法林期间牙龈出血\"}],\"relations\":[]}";
        LlmClientService.ChatResult result = new LlmClientService.ChatResult(
                json, List.of(), 120, 30, 88, "stop", null);
        org.mockito.Mockito.doReturn(result).when(llmClient)
                .chat(anyList(), anyList(), anyDouble(), anyBoolean());
        when(llmClient.estimatedCostOf(120, 30)).thenReturn(0.5);

        LlmGraphEnricher.EnrichOutcome outcome = enricher.enrichWithUsage(chunk(), lexicon);

        assertEquals(120, outcome.usage().promptTokens());
        assertEquals(30, outcome.usage().completionTokens());
        assertEquals(150, outcome.usage().tokens());
        assertEquals(88, outcome.usage().latencyMs());
        assertEquals(0.5, outcome.usage().estimatedCost(), 1e-9);
        assertFalse(outcome.extraction().nodes().isEmpty(), "有实体产出");
    }

    @Test
    @DisplayName("G4 成本观测：模型失败与不可用时用量为零，不阻断增强")
    void enrichWithUsageFailureHasZeroUsage() {
        failWith(new RuntimeException("模型端故障"));
        LlmGraphEnricher.EnrichOutcome failed = enricher.enrichWithUsage(chunk(), lexicon);
        assertTrue(failed.extraction().nodes().isEmpty());
        assertEquals(LlmGraphEnricher.Usage.none(), failed.usage());

        ReflectionTestUtils.setField(enricher, "enabled", false);
        assertEquals(LlmGraphEnricher.Usage.none(), enricher.enrichWithUsage(chunk(), lexicon).usage());
        assertEquals(LlmGraphEnricher.Usage.none(),
                enricher.enrichWithUsage(null, lexicon).usage());
    }

    @Test
    void emptyExtractionAccessors() {
        KnowledgeGraphExtractor.Extraction empty = KnowledgeGraphExtractor.Extraction.empty();
        assertTrue(empty.nodes().isEmpty());
        assertTrue(empty.edges().isEmpty());
        assertTrue(empty.chunks().isEmpty());
        assertEquals(0, empty.edgesOf("任意切片"));
    }
}
