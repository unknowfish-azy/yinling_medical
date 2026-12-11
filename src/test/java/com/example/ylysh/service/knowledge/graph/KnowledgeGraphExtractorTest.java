package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 规则+词表抽取器的口径验证：实体/概念识别、属性边、相互作用边、同主题边，
 * 以及「每条边都能指回原文」这一溯源底线（offset 落在别名上、snippet 能在正文定位）。
 */
class KnowledgeGraphExtractorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private KnowledgeLexicon lexicon;
    private List<KnowledgeChunk> chunks;

    @BeforeEach
    void setUp() throws Exception {
        String json = """
                {
                  "version": "test-1",
                  "entities": [
                    {"name": "华法林", "aliases": ["华法令"], "category": "抗凝药", "weight": 18,
                     "attributes": {"牙龈出血": "观察出血量"}, "related": ["阿司匹林"]},
                    {"name": "阿司匹林", "aliases": ["拜阿司匹林"], "category": "抗血小板药", "weight": 18}
                  ],
                  "concepts": [
                    {"term": "出血", "aliases": ["牙龈出血", "黑便"], "category": "症状"}
                  ]
                }
                """;
        lexicon = KnowledgeLexicon.parse(MAPPER.readTree(json));
        chunks = List.of(
                chunk("抗凝药出血时怎么办",
                        "华法林与阿司匹林同服会增加出血风险。出现牙龈出血时应观察出血量，必要时就医。",
                        List.of("出血", "抗凝")),
                chunk("阿司匹林与胃出血",
                        "阿司匹林可能引起黑便，出现黑便要停药就医。",
                        List.of("出血", "抗凝")));
    }

    private static KnowledgeChunk chunk(String title, String content, List<String> tags) {
        return new KnowledgeChunk(title, title, content, "用药安全", "《抗凝指南》", "中华医学会",
                "2026-01-01", tags, "B");
    }

    private static KnowledgeGraphEdge findEdge(KnowledgeGraphExtractor.Extraction extraction,
                                               String fromKey, String relation, String toKey) {
        for (KnowledgeGraphEdge edge : extraction.edges()) {
            if (edge.fromKey().equals(fromKey) && edge.relation().equals(relation)
                    && edge.toKey().equals(toKey)) {
                return edge;
            }
        }
        return null;
    }

    @Test
    @DisplayName("实体识别：MENTIONS 边的偏移落在别名上，snippet 能在正文定位")
    void mentionEdgeTraceableToOriginalText() {
        KnowledgeGraphExtractor.Extraction extraction = KnowledgeGraphExtractor.extract(chunks, lexicon);
        KnowledgeGraphEdge edge = findEdge(extraction,
                KnowledgeGraphNode.ENTITY_PREFIX + "华法林", KnowledgeGraphEdge.MENTIONS,
                KnowledgeGraphNode.CHUNK_PREFIX + "抗凝药出血时怎么办");

        assertNotNull(edge, "实体出现必须生成 MENTIONS 边");
        String content = chunks.get(0).content();
        assertEquals("华法林", content.substring(edge.offsetStart(), edge.offsetEnd()),
                "偏移必须正好落在实体名上，人工核对才能一眼定位");
        assertTrue(content.contains(edge.snippet()), "证据片段必须能在正文找到：" + edge.snippet());
        assertEquals(KnowledgeGraphEdge.W_MENTIONS, edge.weight(), 0.0001);
    }

    @Test
    @DisplayName("概念识别：术语本身也参与链接，CONCEPT 节点带 MENTIONS 边")
    void conceptTermIsLinked() {
        KnowledgeGraphExtractor.Extraction extraction = KnowledgeGraphExtractor.extract(chunks, lexicon);

        KnowledgeGraphNode concept = null;
        for (KnowledgeGraphNode node : extraction.nodes()) {
            if (node.key().equals(KnowledgeGraphNode.CONCEPT_PREFIX + "出血")) {
                concept = node;
            }
        }
        assertNotNull(concept, "术语应建 CONCEPT 节点");
        assertTrue(concept.aliases().contains("出血"), "术语本身必须参与实体链接");
        assertNotNull(findEdge(extraction, concept.key(), KnowledgeGraphEdge.MENTIONS,
                KnowledgeGraphNode.CHUNK_PREFIX + "抗凝药出血时怎么办"));
    }

    @Test
    @DisplayName("属性抽取：属性键出现在正文时生成 HAS_ATTRIBUTE 边并保留属性值")
    void attributeEdgeCarriesValue() {
        KnowledgeGraphExtractor.Extraction extraction = KnowledgeGraphExtractor.extract(chunks, lexicon);
        KnowledgeGraphEdge edge = findEdge(extraction,
                KnowledgeGraphNode.ENTITY_PREFIX + "华法林", KnowledgeGraphEdge.HAS_ATTRIBUTE,
                KnowledgeGraphNode.CHUNK_PREFIX + "抗凝药出血时怎么办");

        assertNotNull(edge, "属性键在正文出现时应生成 HAS_ATTRIBUTE 边");
        assertEquals("牙龈出血", edge.props().get("attribute"));
        assertEquals("观察出血量", edge.props().get("value"));
        assertTrue(chunks.get(0).content().contains(edge.snippet()));
    }

    @Test
    @DisplayName("关系抽取：同句含「同服」线索升级为 INTERACTS_WITH，而非普通共现")
    void interactionCueUpgradesCoOccurrence() {
        KnowledgeGraphExtractor.Extraction extraction = KnowledgeGraphExtractor.extract(chunks, lexicon);
        KnowledgeGraphEdge interaction = findEdge(extraction,
                KnowledgeGraphNode.ENTITY_PREFIX + "华法林", KnowledgeGraphEdge.INTERACTS_WITH,
                KnowledgeGraphNode.ENTITY_PREFIX + "阿司匹林");

        assertNotNull(interaction, "同句出现「同服」应升级为相互作用边");
        assertTrue(chunks.get(0).content().contains(interaction.snippet()));
        assertEquals(KnowledgeGraphEdge.W_INTERACTS, interaction.weight(), 0.0001);
    }

    @Test
    @DisplayName("主题与同主题：标签建 topic 节点，两个条目共享 ≥2 标签生成 SAME_TOPIC")
    void topicNodesAndSameTopicEdges() {
        KnowledgeGraphExtractor.Extraction extraction = KnowledgeGraphExtractor.extract(chunks, lexicon);

        boolean hasTopic = extraction.nodes().stream()
                .anyMatch(node -> node.key().equals(KnowledgeGraphNode.TOPIC_PREFIX + "抗凝"));
        assertTrue(hasTopic, "词表外主题应由标签补足");

        KnowledgeGraphEdge sameTopic = findEdge(extraction,
                KnowledgeGraphNode.CHUNK_PREFIX + "抗凝药出血时怎么办", KnowledgeGraphEdge.SAME_TOPIC,
                KnowledgeGraphNode.CHUNK_PREFIX + "阿司匹林与胃出血");
        assertNotNull(sameTopic, "共享标签 ≥2 的条目之间应有 SAME_TOPIC 边");
        assertFalse(sameTopic.snippet().isBlank(), "同主题边也要带证据片段");
    }

    @Test
    @DisplayName("边幂等：同一条关系片段只产生一个 edge_key")
    void edgeKeysAreUnique() {
        KnowledgeGraphExtractor.Extraction extraction = KnowledgeGraphExtractor.extract(chunks, lexicon);
        Set<String> keys = new LinkedHashSet<>();
        for (KnowledgeGraphEdge edge : extraction.edges()) {
            assertTrue(keys.add(edge.edgeKey()), "重复边键会导致落库覆盖或重复：" + edge.edgeKey());
        }
    }

    @Test
    @DisplayName("增量分组：哈希一致复用、内容变更重抽、条目移除删除")
    void reusePlanSplitsChunks() {
        Map<String, String> existing = new LinkedHashMap<>();
        existing.put("抗凝药出血时怎么办",
                KnowledgeGraphEdge.md5(chunks.get(0).text()));
        existing.put("已下线条目", "old-hash");

        KnowledgeGraphExtractor.ReusePlan plan = KnowledgeGraphExtractor.planReuse(chunks, existing);

        assertEquals(1, plan.reused().size(), "正文未变的条目应复用旧边");
        assertEquals("抗凝药出血时怎么办", plan.reused().get(0).key());
        assertEquals(1, plan.reextract().size(), "新增/变更条目需要重抽");
        assertEquals("阿司匹林与胃出血", plan.reextract().get(0).key());
        assertEquals(List.of("已下线条目"), plan.deleted(), "库里已有但文档中消失的条目要删边");
    }

    @Test
    @DisplayName("复用切片：keepEdgeChunks 内的切片不再生成边，但实体仍参与同主题计算")
    void reusedChunksKeepEdgesSkipped() {
        Set<String> keep = Set.of("抗凝药出血时怎么办");
        KnowledgeGraphExtractor.Extraction extraction = KnowledgeGraphExtractor.extract(chunks, lexicon, keep);

        KnowledgeGraphEdge mentions = findEdge(extraction,
                KnowledgeGraphNode.ENTITY_PREFIX + "华法林", KnowledgeGraphEdge.MENTIONS,
                KnowledgeGraphNode.CHUNK_PREFIX + "抗凝药出血时怎么办");
        assertTrue(mentions == null, "复用切片的旧边在库里，不应重复生成");
        assertFalse(extraction.chunks().get("抗凝药出血时怎么办").entities().isEmpty(),
                "复用切片的实体集合仍要参与同主题计算");
    }

    @Test
    @DisplayName("极端输入：空文档、空词表、空正文都不抛异常")
    void emptyInputsAreTolerated() {
        KnowledgeGraphExtractor.Extraction empty =
                KnowledgeGraphExtractor.extract(null, null);
        assertNotNull(empty);
        assertTrue(empty.nodes().isEmpty());
        assertTrue(empty.edges().isEmpty());

        KnowledgeGraphExtractor.Extraction blank = KnowledgeGraphExtractor.extract(
                List.of(new KnowledgeChunk("空条目", "空条目", "", "", "", "", "", null, "")),
                lexicon);
        assertNotNull(blank);
        assertTrue(blank.nodes().stream().anyMatch(node -> node.isChunk()), "空正文也应保留 chunk 节点");

        assertTrue(KnowledgeGraphExtractor.planReuse(null, null).deleted().isEmpty());
    }
}
