package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    /** 泛化词：不携带具体医学语义，入图后会把大量无关切片串成噪声种子 */
    private static final Set<String> DEFAULT_STOP_WORDS = Set.of(
            "医生", "医嘱", "剂量", "不适", "服药", "下次服药", "口服药", "保健品",
            "注意事项", "家属", "患者", "老人", "护理", "治疗", "时间", "情况", "问题");

    private final LlmClientService llmClient;
    private final ObjectMapper objectMapper;

    @Value("${care.rag.graph.llm-extract:false}")
    private boolean enabled = false;

    /** 严格关系校验：模型声明「相互作用」但证据句无线索词时降级为共现 */
    @Value("${care.rag.graph.llm-strict-relation:true}")
    private boolean strictRelation = true;

    /** 追加停用词，逗号分隔；用于按社区语料补充泛化词 */
    @Value("${care.rag.graph.llm-stop-words:}")
    private String extraStopWords = "";

    /** 停用词集合（归一化后），懒加载 */
    private volatile Set<String> stopWords;

    /** 归一化别名 → 词表实体名；词表由调用方传入（它不是 Spring Bean） */
    private Map<String, String> aliasMap(KnowledgeLexicon lexicon) {
        Map<String, String> map = new LinkedHashMap<>();
        if (lexicon == null) {
            return map;
        }
        for (KnowledgeLexicon.EntityRule rule : lexicon.entities()) {
            map.putIfAbsent(normalize(rule.name()), rule.name());
            for (String alias : rule.aliases()) {
                if (alias != null && alias.length() >= 2) {
                    map.putIfAbsent(normalize(alias), rule.name());
                }
            }
        }
        return map;
    }

    /**
     * 归一化：NFKC 折叠全角/半角与兼容字符，再去掉内部空白。
     * 「拜阿司匹灵」与「拜阿司匹林」这类差异靠词表别名回链解决，不在这里做语义合并。
     */
    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return Normalizer.normalize(text.trim(), Normalizer.Form.NFKC).replaceAll("\\s+", "");
    }

    private Set<String> stopWords() {
        if (stopWords == null) {
            Set<String> words = new LinkedHashSet<>(DEFAULT_STOP_WORDS);
            if (extraStopWords != null && !extraStopWords.isBlank()) {
                for (String word : extraStopWords.split("[,，]")) {
                    if (!word.isBlank()) {
                        words.add(normalize(word));
                    }
                }
            }
            stopWords = words;
        }
        return stopWords;
    }

    /** 与词表实体存在包含关系但不完全同名：不自动合并，标记待人工确认（医学领域误合并代价高） */
    private boolean needsReview(String name, Map<String, String> aliases) {
        for (String alias : aliases.keySet()) {
            if (alias.length() >= 2 && (name.contains(alias) || alias.contains(name))) {
                return true;
            }
        }
        return false;
    }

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
     * <p>需要统计 Token 与成本的调用方请改用 {@link #enrichWithUsage}，避免用量信息被丢弃。
     */
    public KnowledgeGraphExtractor.Extraction enrich(KnowledgeChunk chunk, KnowledgeLexicon lexicon) {
        return enrichWithUsage(chunk, lexicon).extraction();
    }

    /**
     * 增强抽取并带回本次调用的用量（token、耗时、估算成本），供构建层累计成本观测。
     * <p>失败、超时与不可用同样返回空结果，用量为零，不阻断图谱构建。
     */
    public EnrichOutcome enrichWithUsage(KnowledgeChunk chunk, KnowledgeLexicon lexicon) {
        if (chunk == null || !available()) {
            return EnrichOutcome.empty();
        }
        String content = chunk.content() == null ? "" : chunk.content();
        if (content.length() < 20) {
            return EnrichOutcome.empty();
        }
        try {
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", PROMPT));
            messages.add(Map.of("role", "user", "content", "原文：\n" + content));
            LlmClientService.ChatResult response = llmClient.chat(messages, List.of(), 0.0, true);
            String reply = response == null ? "" : response.content();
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
                String name = normalize(item.path("name").asText(""));
                String evidence = item.path("evidence").asText("").trim();
                int position = content.indexOf(evidence);
                // D4：先过滤泛化词，再尝试回链词表实体，避免同一实体出现两个节点
                if (name.length() < 2 || evidence.isEmpty() || position < 0
                        || stopWords().contains(name)) {
                    continue;
                }
                String canonical = aliasMap(lexicon).get(name);
                String type = KnowledgeGraphNode.TYPE_CONCEPT.equalsIgnoreCase(item.path("type").asText())
                        ? KnowledgeGraphNode.TYPE_CONCEPT : KnowledgeGraphNode.TYPE_ENTITY;
                String nodeKey = canonical != null
                        ? KnowledgeGraphNode.ENTITY_PREFIX + canonical
                        : (type.equals(KnowledgeGraphNode.TYPE_CONCEPT)
                        ? KnowledgeGraphNode.CONCEPT_PREFIX : KnowledgeGraphNode.ENTITY_PREFIX) + name;
                Map<String, Object> props = new LinkedHashMap<>();
                props.put("source", "llm");
                if (canonical == null && needsReview(name, aliasMap(lexicon))) {
                    props.put("needsReview", "true");
                }
                String display = canonical == null ? name : canonical;
                nodes.add(new KnowledgeGraphNode(nodeKey, canonical == null ? type
                        : KnowledgeGraphNode.TYPE_ENTITY, display, "", List.of(display), props, ""));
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
                String from = nodeKeyByName.get(normalize(item.path("from").asText("")));
                String to = nodeKeyByName.get(normalize(item.path("to").asText("")));
                String evidence = item.path("evidence").asText("").trim();
                int position = content.indexOf(evidence);
                if (from == null || to == null || from.equals(to) || evidence.isEmpty() || position < 0) {
                    continue;
                }
                // D5：模型声明的相互作用必须有同句线索词佐证，否则降级为共现并留痕
                boolean declaresInteraction = "INTERACTS_WITH".equalsIgnoreCase(
                        item.path("relation").asText());
                boolean cued = KnowledgeGraphExtractor.INTERACTION_CUES.stream()
                        .anyMatch(evidence::contains);
                boolean downgrade = declaresInteraction && !cued && strictRelation;
                String relation = declaresInteraction && (!strictRelation || cued)
                        ? KnowledgeGraphEdge.INTERACTS_WITH : KnowledgeGraphEdge.CO_OCCURS;
                Map<String, Object> props = new LinkedHashMap<>();
                props.put("source", "llm");
                if (downgrade) {
                    props.put("downgraded", "true");
                }
                edges.add(new KnowledgeGraphEdge(from, to, relation,
                        KnowledgeGraphEdge.weightOf(relation), chunk.key(), evidence, position,
                        position + evidence.length(), contentHash, props));
                relationCount++;
            }
            return new EnrichOutcome(
                    new KnowledgeGraphExtractor.Extraction(nodes, edges, Map.of()), usageOf(response));
        } catch (Exception e) {
            log.debug("切片「{}」的模型增强抽取失败，按规则抽取结果继续：{}", chunk.key(), e.getMessage());
            return EnrichOutcome.empty();
        }
    }

    /** 从模型响应换算用量：token 为负按 0 处理，成本按配置单价估算（未配置时为 0） */
    private Usage usageOf(LlmClientService.ChatResult response) {
        if (response == null) {
            return Usage.none();
        }
        int promptTokens = Math.max(0, response.promptTokens());
        int completionTokens = Math.max(0, response.completionTokens());
        return new Usage(promptTokens, completionTokens, Math.max(0, response.latencyMs()),
                estimatedCostOf(promptTokens, completionTokens));
    }

    private double estimatedCostOf(int promptTokens, int completionTokens) {
        try {
            return llmClient.estimatedCostOf(promptTokens, completionTokens);
        } catch (Exception e) {
            // 单价未配置或客户端不支持计价时只统计 token，不影响增强结果
            return 0;
        }
    }

    /**
     * 单次增强调用的用量：输入/输出 token、模型耗时与估算成本。
     * <p>成本口径与 {@link LlmClientService#estimatedCostOf(int, int)} 一致（每百万 token 单价），
     * 单价为 0 时估算成本为 0，只保留 token 统计。
     */
    public record Usage(int promptTokens, int completionTokens, long latencyMs, double estimatedCost) {

        public static Usage none() {
            return new Usage(0, 0, 0, 0);
        }

        public int tokens() {
            return promptTokens + completionTokens;
        }
    }

    /** 增强结果与用量的组合：构建层据此累计 Token 与成本，失败时为空结果 + 零用量 */
    public record EnrichOutcome(KnowledgeGraphExtractor.Extraction extraction, Usage usage) {

        public static EnrichOutcome empty() {
            return new EnrichOutcome(KnowledgeGraphExtractor.Extraction.empty(), Usage.none());
        }
    }
}
