package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 可选的大模型图谱增强：仅对「词表实体命中不足 2 个」的切片调用一次轻量模型，
 * 抽取词表外的实体与关系。默认关闭（{@code care.rag.graph.llm-extract=false}），
 * 关闭时行为与纯规则抽取完全一致。
 * <p>
 * 安全边界：模型返回的 {@code evidence} 必须是切片正文的真子串，否则丢弃；
 * 最多 8 个实体 / 12 条关系；结果标记 {@code props.source=llm} 便于区分人工词表与模型补充。
 * 任何失败按切片吞掉，不阻断图谱构建。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmGraphEnricher {

    private static final int MAX_ENTITIES = 8;
    private static final int MAX_RELATIONS = 12;

    private static final String PROMPT = """
            你是知识图谱抽取器。只输出一个 JSON 对象，不要输出其他文字：
            {"entities":[{"name":"实体名","type":"ENTITY或CONCEPT","evidence":"原文片段"}],
             "relations":[{"from":"实体A","to":"实体B","relation":"INTERACTS_WITH或CO_OCCURS","evidence":"原文片段"}]}
            规则：实体不超过 8 个、关系不超过 12 条；evidence 必须是原文中连续出现的一句话片段，
            不得改写、不得概括；没有把握就不要输出。
            """;

    private final LlmClientService llmClient;
    private final ObjectMapper objectMapper;

    @Value("${care.rag.graph.llm-extract:false}")
    private boolean enabled = false;

    /** 是否真正可用：开关打开且模型在线 */
    public boolean available() {
        if (!enabled) {
            return false;
        }
        try {
            return llmClient.isAvailable();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 对单个切片做增强抽取，返回需要追加的节点与边；失败返回空结果。
     */
    public KnowledgeGraphExtractor.Extraction enrich(KnowledgeChunk chunk) {
        if (chunk == null || !available()) {
            return KnowledgeGraphExtractor.Extraction.empty();
        }
        String content = chunk.content() == null ? "" : chunk.content();
        if (content.length() < 20) {
            return KnowledgeGraphExtractor.Extraction.empty();
        }
        try {
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", PROMPT));
            messages.add(Map.of("role", "user", "content", "原文：\n" + content));
            String reply = llmClient.chat(messages, List.of(), 0.0, true).content();
            JsonNode root = objectMapper.readTree(reply == null ? "" : reply);
            String chunkNodeKey = KnowledgeGraphNode.CHUNK_PREFIX + chunk.key();
            String contentHash = KnowledgeGraphEdge.md5(chunk.text());
            List<KnowledgeGraphNode> nodes = new ArrayList<>();
            List<KnowledgeGraphEdge> edges = new ArrayList<>();
            Map<String, String> nodeKeyByName = new LinkedHashMap<>();

            int entityCount = 0;
            for (JsonNode item : root.path("entities")) {
                if (entityCount >= MAX_ENTITIES) {
                    break;
                }
                String name = item.path("name").asText("").trim();
                String evidence = item.path("evidence").asText("").trim();
                int position = content.indexOf(evidence);
                if (name.length() < 2 || evidence.isEmpty() || position < 0) {
                    continue;
                }
                String type = KnowledgeGraphNode.TYPE_CONCEPT.equalsIgnoreCase(item.path("type").asText())
                        ? KnowledgeGraphNode.TYPE_CONCEPT : KnowledgeGraphNode.TYPE_ENTITY;
                String nodeKey = (type.equals(KnowledgeGraphNode.TYPE_CONCEPT)
                        ? KnowledgeGraphNode.CONCEPT_PREFIX : KnowledgeGraphNode.ENTITY_PREFIX) + name;
                nodes.add(new KnowledgeGraphNode(nodeKey, type, name, "", List.of(name),
                        Map.of("source", "llm"), ""));
                edges.add(new KnowledgeGraphEdge(nodeKey, chunkNodeKey,
                        KnowledgeGraphEdge.MENTIONS, KnowledgeGraphEdge.W_MENTIONS, chunk.key(),
                        evidence, position, position + evidence.length(), contentHash,
                        Map.of("source", "llm")));
                nodeKeyByName.put(name, nodeKey);
                entityCount++;
            }
            int relationCount = 0;
            for (JsonNode item : root.path("relations")) {
                if (relationCount >= MAX_RELATIONS) {
                    break;
                }
                String from = nodeKeyByName.get(item.path("from").asText("").trim());
                String to = nodeKeyByName.get(item.path("to").asText("").trim());
                String evidence = item.path("evidence").asText("").trim();
                int position = content.indexOf(evidence);
                if (from == null || to == null || from.equals(to) || evidence.isEmpty() || position < 0) {
                    continue;
                }
                String relation = "INTERACTS_WITH".equalsIgnoreCase(item.path("relation").asText())
                        ? KnowledgeGraphEdge.INTERACTS_WITH : KnowledgeGraphEdge.CO_OCCURS;
                edges.add(new KnowledgeGraphEdge(from, to, relation,
                        KnowledgeGraphEdge.weightOf(relation), chunk.key(), evidence, position,
                        position + evidence.length(), contentHash, Map.of("source", "llm")));
                relationCount++;
            }
            return new KnowledgeGraphExtractor.Extraction(nodes, edges, Map.of());
        } catch (Exception e) {
            log.debug("切片「{}」的模型增强抽取失败，按规则抽取结果继续：{}", chunk.key(), e.getMessage());
            return KnowledgeGraphExtractor.Extraction.empty();
        }
    }
}
