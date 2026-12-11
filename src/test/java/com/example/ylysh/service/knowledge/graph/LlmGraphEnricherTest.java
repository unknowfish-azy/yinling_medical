package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * D4 实体归一化与 D5 关系线索词兜底：确保模型补充的节点不会污染检索、也不会把
 * 无依据的并列关系升级为医学「相互作用」。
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

    private KnowledgeGraphExtractor.Extraction run(String json) {
        when(llmClient.chat(anyList(), anyList(), anyDouble(), anyBoolean()))
                .thenReturn(new LlmClientService.ChatResult(json, List.of(), 0, 0, 10, "stop", null));
        return enricher.enrich(new KnowledgeChunk("抗凝药出血时怎么办", "抗凝药出血时怎么办",
                CONTENT, "用药安全", "《抗凝指南》", "中华医学会", "2026-01-01",
                List.of("出血"), "B"), lexicon);
    }

    @Test
    @DisplayName("D4：泛化词被过滤，别名回链词表实体，包含关系标记待人工复核")
    void normalizesAndFiltersEntities() {
        String json = """
                {"entities":[
                  {"name":"医生","type":"ENTITY","evidence":"医生建议先停药"},
                  {"name":"拜阿司匹灵","type":"ENTITY","evidence":"与阿司匹林同服会增加出血风险"},
                  {"name":"血压","type":"ENTITY","evidence":"老人服用华法林期间牙龈出血"}
                ],"relations":[]}""";

        KnowledgeGraphExtractor.Extraction result = run(json);
        List<String> names = result.nodes().stream().map(KnowledgeGraphNode::name).toList();

        assertFalse(names.contains("医生"), "泛化词不应入图：" + names);
        assertTrue(names.contains("阿司匹林"), "别名应回链到词表实体：" + names);
        assertEquals(KnowledgeGraphNode.ENTITY_PREFIX + "阿司匹林",
                result.nodes().stream().filter(node -> "阿司匹林".equals(node.name()))
                        .findFirst().orElseThrow().key());
        KnowledgeGraphNode review = result.nodes().stream()
                .filter(node -> "血压".equals(node.name())).findFirst().orElseThrow();
        assertEquals("true", review.props().get("needsReview"), "与词表实体存在包含关系应标记待复核");
    }

    @Test
    @DisplayName("D5：声明相互作用但证据无线索词时降级为共现并留痕")
    void downgradesInteractionWithoutCue() {
        String json = """
                {"entities":[
                  {"name":"华法林","type":"ENTITY","evidence":"老人服用华法林期间牙龈出血"},
                  {"name":"阿司匹林","type":"ENTITY","evidence":"与阿司匹林同服会增加出血风险"}
                ],"relations":[
                  {"from":"华法林","to":"阿司匹林","relation":"INTERACTS_WITH",
                   "evidence":"老人服用华法林期间牙龈出血"}
                ]}""";

        KnowledgeGraphExtractor.Extraction result = run(json);
        KnowledgeGraphEdge edge = result.edges().stream()
                .filter(item -> KnowledgeGraphEdge.CO_OCCURS.equals(item.relation()))
                .findFirst().orElseThrow();

        assertEquals("true", edge.props().get("downgraded"), "降级关系应留痕");
        assertTrue(result.edges().stream()
                .noneMatch(item -> KnowledgeGraphEdge.INTERACTS_WITH.equals(item.relation())),
                "无线索词不应保留相互作用");
    }

    @Test
    @DisplayName("D5：证据含同句线索词时保留相互作用")
    void keepsInteractionWithCue() {
        String json = """
                {"entities":[
                  {"name":"华法林","type":"ENTITY","evidence":"老人服用华法林期间牙龈出血"},
                  {"name":"阿司匹林","type":"ENTITY","evidence":"与阿司匹林同服会增加出血风险"}
                ],"relations":[
                  {"from":"华法林","to":"阿司匹林","relation":"INTERACTS_WITH",
                   "evidence":"与阿司匹林同服会增加出血风险"}
                ]}""";

        KnowledgeGraphExtractor.Extraction result = run(json);

        assertTrue(result.edges().stream()
                .anyMatch(item -> KnowledgeGraphEdge.INTERACTS_WITH.equals(item.relation())),
                "线索词命中时应保留相互作用");
    }
}