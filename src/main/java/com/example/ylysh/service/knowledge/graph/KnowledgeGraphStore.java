package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 知识图谱存储层：启动加载、增量重建、内存只读图对外供给。
 * <p>
 * 与 {@code KnowledgeVectorStore} 同模式：库表为空时异步构建，任何异常都只降级为空图，
 * 不阻断启动与问答；索引元数据记录「文档哈希 + 抽取器版本 + 词表版本」三者，
 * 三者都未变时直接跳过重建，避免每次启动重算约 200 条切片的实体与关系。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeGraphStore {

    static final String META_DOCUMENT_HASH = "graph_document_hash";
    static final String META_EXTRACT_VERSION = "graph_extract_version";
    static final String META_LEXICON_VERSION = "graph_lexicon_version";
    static final String META_BUILT_AT = "graph_built_at";

    /** 单批写入边的条数：太大容易顶到 MySQL 包体上限，太小往返次数多 */
    private static final int EDGE_BATCH = 200;

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final CareKnowledgeService careKnowledgeService;
    private final LlmGraphEnricher llmGraphEnricher;

    @Value("${care.rag.graph.enabled:true}")
    private boolean enabled = true;

    @Value("${care.rag.graph.auto-build:true}")
    private boolean autoBuild = true;

    private volatile KnowledgeGraph graph = KnowledgeGraph.EMPTY;
    private volatile String documentHash = "";
    private volatile String extractVersion = "";
    private volatile String lexiconVersion = "";
    private volatile String builtAt = "";

    private final Object buildLock = new Object();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "knowledge-graph-build");
        thread.setDaemon(true);
        return thread;
    });

    @PostConstruct
    void init() {
        if (!enabled) {
            log.info("知识图谱功能已关闭（care.rag.graph.enabled=false），检索退回关键词+向量");
            return;
        }
        try {
            load();
        } catch (Exception e) {
            // 库表尚未迁移完成时不能拖垮启动，退化为空图（等价于未启用图谱检索）
            log.warn("知识图谱读取失败，将降级为关键词+向量检索：{}", e.getMessage());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void autoBuildIfAbsent() {
        if (!enabled || !autoBuild || !graph.empty()) {
            return;
        }
        executor.submit(() -> {
            try {
                rebuild(careKnowledgeService.library());
            } catch (Exception e) {
                log.warn("知识图谱自动构建失败，检索退回关键词+向量：{}", e.getMessage());
            }
        });
    }

    public boolean enabled() {
        return enabled;
    }

    /** 图是否可用：关闭开关、未构建或构建失败时返回 false，调用方退回原检索链路 */
    public boolean ready() {
        return enabled && !graph.empty();
    }

    public KnowledgeGraph graph() {
        return graph;
    }

    /** 从库里把节点与边读回内存；启动与重建后各一次 */
    public synchronized void load() {
        List<KnowledgeGraphNode> nodes = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT node_key, node_type, name, category, aliases, props_json, content_hash "
                        + "FROM knowledge_graph_node")) {
            nodes.add(new KnowledgeGraphNode(
                    text(row.get("node_key")), text(row.get("node_type")), text(row.get("name")),
                    text(row.get("category")), splitAliases(text(row.get("aliases"))),
                    parseProps(text(row.get("props_json"))), text(row.get("content_hash"))));
        }
        List<KnowledgeGraphEdge> edges = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT from_key, to_key, relation, weight, chunk_key, snippet, offset_start, "
                        + "offset_end, content_hash, props_json FROM knowledge_graph_edge")) {
            edges.add(new KnowledgeGraphEdge(
                    text(row.get("from_key")), text(row.get("to_key")), text(row.get("relation")),
                    doubleOf(row.get("weight")), text(row.get("chunk_key")), text(row.get("snippet")),
                    intOf(row.get("offset_start")), intOf(row.get("offset_end")),
                    text(row.get("content_hash")), parseProps(text(row.get("props_json")))));
        }
        this.graph = new KnowledgeGraph(nodes, edges);
        this.documentHash = meta(META_DOCUMENT_HASH);
        this.extractVersion = meta(META_EXTRACT_VERSION);
        this.lexiconVersion = meta(META_LEXICON_VERSION);
        this.builtAt = meta(META_BUILT_AT);
        log.info("知识图谱加载完成：{} 个节点，{} 条边", nodes.size(), edges.size());
    }

    /**
     * 增量重建：未变更切片复用旧边，仅对新增/变更切片重抽；节点整体重建。
     * 文档哈希、抽取器版本、词表版本都未变时直接跳过，返回 {@code reused=true}。
     */
    public BuildReport rebuild(List<KnowledgeChunk> source) {
        if (!enabled) {
            return new BuildReport(0, 0, 0, 0, 0, true, "知识图谱功能已关闭");
        }
        synchronized (buildLock) {
            long start = System.currentTimeMillis();
            try {
                List<KnowledgeChunk> current = source == null ? List.of() : source;
                String lexiconVer = safeLexiconVersion();
                String hash = documentHash(current);
                if (!graph.empty() && hash.equals(documentHash)
                        && KnowledgeGraphExtractor.VERSION.equals(extractVersion)
                        && lexiconVer.equals(lexiconVersion)) {
                    return new BuildReport(graph.nodes().size(), graph.edges().size(),
                            current.size(), 0, System.currentTimeMillis() - start, true,
                            "文档、抽取器与词表均未变化，跳过重建");
                }
                if (current.isEmpty()) {
                    clearAll();
                    this.graph = KnowledgeGraph.EMPTY;
                    upsertMeta(hash, lexiconVer);
                    return new BuildReport(0, 0, 0, 0, System.currentTimeMillis() - start, false,
                            "知识库为空，已清空图谱");
                }

                KnowledgeGraphExtractor.ReusePlan plan = KnowledgeGraphExtractor.planReuse(
                        current, existingChunkHashes());
                Set<String> keepEdgeChunks = new LinkedHashSet<>();
                for (KnowledgeChunk chunk : plan.reused()) {
                    keepEdgeChunks.add(chunk.key());
                }
                KnowledgeLexicon lexicon = safeLexicon();
                KnowledgeGraphExtractor.Extraction extraction = KnowledgeGraphExtractor.extract(
                        current, lexicon, keepEdgeChunks);
                extraction = enrichIfNeeded(extraction, plan);

                replaceNodes(extraction.nodes());
                deleteEdgesOf(plan, keepEdgeChunks);
                insertEdges(extraction.edges());
                upsertMeta(hash, lexiconVer);
                load();

                long elapsed = System.currentTimeMillis() - start;
                log.info("知识图谱重建完成：{} 节点，{} 边（复用 {} 条，重抽 {} 条，删除 {} 条），耗时 {} ms",
                        extraction.nodes().size(), extraction.edges().size(), plan.reused().size(),
                        plan.reextract().size(), plan.deleted().size(), elapsed);
                return new BuildReport(extraction.nodes().size(), extraction.edges().size(),
                        plan.reused().size(), plan.reextract().size(), elapsed, false, "");
            } catch (Exception e) {
                // 构建失败不阻断问答：保留旧图（若有），本次返回失败报告
                log.warn("知识图谱重建失败，检索退回关键词+向量：{}", e.getMessage());
                return new BuildReport(graph.nodes().size(), graph.edges().size(), 0, 0,
                        System.currentTimeMillis() - start, false, "重建失败：" + e.getMessage());
            }
        }
    }

    /** 索引自检：节点/边数量、关系分布、版本与构建时间 */
    public Map<String, Object> stats() {
        Map<String, Object> data = new LinkedHashMap<>(graph.stats());
        data.put("enabled", enabled);
        data.put("autoBuild", autoBuild);
        data.put("ready", ready());
        data.put("documentHash", documentHash);
        data.put("extractVersion", extractVersion);
        data.put("currentExtractVersion", KnowledgeGraphExtractor.VERSION);
        data.put("lexiconVersion", lexiconVersion);
        data.put("builtAt", builtAt);
        return data;
    }

    /** 仅测试用：绕过库表直接注入内存图，用于验证检索排序与路径 */
    void seed(KnowledgeGraph seeded) {
        this.graph = seeded == null ? KnowledgeGraph.EMPTY : seeded;
        this.documentHash = "seed";
        this.extractVersion = KnowledgeGraphExtractor.VERSION;
        this.lexiconVersion = "seed";
    }

    /**
     * 可选的大模型增强：只对词表命中不足 2 个实体的重抽切片调用，
     * 增强失败一律忽略，构建继续。
     */
    private KnowledgeGraphExtractor.Extraction enrichIfNeeded(
            KnowledgeGraphExtractor.Extraction extraction, KnowledgeGraphExtractor.ReusePlan plan) {
        if (llmGraphEnricher == null || !llmGraphEnricher.available()) {
            return extraction;
        }
        List<KnowledgeGraphNode> nodes = new ArrayList<>(extraction.nodes());
        Set<String> nodeKeys = new LinkedHashSet<>();
        for (KnowledgeGraphNode node : nodes) {
            nodeKeys.add(node.key());
        }
        List<KnowledgeGraphEdge> edges = new ArrayList<>(extraction.edges());
        for (KnowledgeChunk chunk : plan.reextract()) {
            KnowledgeGraphExtractor.ChunkExtraction summary = extraction.chunks().get(chunk.key());
            if (summary != null && summary.entities().size() >= 2) {
                continue;
            }
            KnowledgeGraphExtractor.Extraction extra = llmGraphEnricher.enrich(chunk);
            for (KnowledgeGraphNode node : extra.nodes()) {
                if (nodeKeys.add(node.key())) {
                    nodes.add(node);
                }
            }
            edges.addAll(extra.edges());
        }
        return new KnowledgeGraphExtractor.Extraction(List.copyOf(nodes), List.copyOf(edges),
                extraction.chunks());
    }

    private void replaceNodes(List<KnowledgeGraphNode> nodes) {
        jdbc.update("DELETE FROM knowledge_graph_node");
        List<Object[]> batch = new ArrayList<>();
        for (KnowledgeGraphNode node : nodes) {
            batch.add(new Object[]{node.key(), node.type(), node.name(), blank(node.category()),
                    String.join(",", node.aliases()), toJson(node.props()), blank(node.contentHash())});
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO knowledge_graph_node "
                    + "(node_key, node_type, name, category, aliases, props_json, content_hash) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?) "
                    + "ON DUPLICATE KEY UPDATE node_type = VALUES(node_type), name = VALUES(name), "
                    + "category = VALUES(category), aliases = VALUES(aliases), "
                    + "props_json = VALUES(props_json), content_hash = VALUES(content_hash)", batch);
        }
    }

    private void deleteEdgesOf(KnowledgeGraphExtractor.ReusePlan plan, Set<String> keepEdgeChunks) {
        Set<String> staleKeys = new LinkedHashSet<>();
        for (KnowledgeChunk chunk : plan.reextract()) {
            staleKeys.add(chunk.key());
        }
        staleKeys.addAll(plan.deleted());
        if (!staleKeys.isEmpty()) {
            List<Object> args = new ArrayList<>(staleKeys);
            jdbc.update("DELETE FROM knowledge_graph_edge WHERE chunk_key IN ("
                    + placeholders(staleKeys.size()) + ")", args.toArray());
            List<Object> chunkNodeArgs = new ArrayList<>();
            for (String key : plan.deleted()) {
                chunkNodeArgs.add(KnowledgeGraphNode.CHUNK_PREFIX + key);
            }
            if (!chunkNodeArgs.isEmpty()) {
                jdbc.update("DELETE FROM knowledge_graph_edge WHERE from_key IN ("
                                + placeholders(chunkNodeArgs.size()) + ") OR to_key IN ("
                                + placeholders(chunkNodeArgs.size()) + ")",
                        concat(chunkNodeArgs, chunkNodeArgs));
            }
        }
        if (!keepEdgeChunks.isEmpty()) {
            log.debug("复用 {} 条切片的旧边，不重复抽取", keepEdgeChunks.size());
        }
    }

    private void insertEdges(List<KnowledgeGraphEdge> edges) {
        String sql = "INSERT INTO knowledge_graph_edge "
                + "(edge_key, from_key, to_key, relation, weight, chunk_key, snippet, offset_start, "
                + "offset_end, content_hash, props_json) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE weight = VALUES(weight), snippet = VALUES(snippet), "
                + "offset_start = VALUES(offset_start), offset_end = VALUES(offset_end), "
                + "content_hash = VALUES(content_hash), props_json = VALUES(props_json)";
        List<Object[]> batch = new ArrayList<>();
        for (KnowledgeGraphEdge edge : edges) {
            batch.add(new Object[]{edge.edgeKey(), edge.fromKey(), edge.toKey(), edge.relation(),
                    edge.weight(), edge.chunkKey(), abbreviate(edge.snippet(), 480),
                    edge.offsetStart(), edge.offsetEnd(), blank(edge.contentHash()),
                    abbreviate(toJson(edge.props()), 950)});
            if (batch.size() >= EDGE_BATCH) {
                jdbc.batchUpdate(sql, batch);
                batch = new ArrayList<>();
            }
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate(sql, batch);
        }
    }

    private void clearAll() {
        jdbc.update("DELETE FROM knowledge_graph_edge");
        jdbc.update("DELETE FROM knowledge_graph_node");
        this.documentHash = "";
        this.extractVersion = "";
        this.lexiconVersion = "";
        this.builtAt = "";
    }

    private Map<String, String> existingChunkHashes() {
        Map<String, String> map = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT node_key, content_hash FROM knowledge_graph_node WHERE node_type = 'CHUNK'")) {
            String key = text(row.get("node_key"));
            if (key.startsWith(KnowledgeGraphNode.CHUNK_PREFIX)) {
                key = key.substring(KnowledgeGraphNode.CHUNK_PREFIX.length());
            }
            if (!key.isEmpty()) {
                map.put(key, text(row.get("content_hash")));
            }
        }
        return map;
    }

    private KnowledgeLexicon safeLexicon() {
        try {
            KnowledgeLexicon lexicon = careKnowledgeService.lexiconSnapshot();
            return lexicon == null ? KnowledgeLexicon.defaults() : lexicon;
        } catch (Exception e) {
            log.warn("词表快照获取失败，图谱抽取退化为标签主题：{}", e.getMessage());
            return KnowledgeLexicon.defaults();
        }
    }

    private String safeLexiconVersion() {
        try {
            KnowledgeLexicon lexicon = careKnowledgeService.lexiconSnapshot();
            return lexicon == null ? "" : lexicon.version();
        } catch (Exception e) {
            return "";
        }
    }

    private void upsertMeta(String hash, String lexiconVer) {
        this.documentHash = hash;
        this.extractVersion = KnowledgeGraphExtractor.VERSION;
        this.lexiconVersion = lexiconVer;
        this.builtAt = String.valueOf(System.currentTimeMillis());
        upsertIndexMeta(META_DOCUMENT_HASH, hash);
        upsertIndexMeta(META_EXTRACT_VERSION, KnowledgeGraphExtractor.VERSION);
        upsertIndexMeta(META_LEXICON_VERSION, lexiconVer);
        upsertIndexMeta(META_BUILT_AT, builtAt);
    }

    private void upsertIndexMeta(String key, String value) {
        jdbc.update("INSERT INTO knowledge_index_meta (meta_key, meta_value) VALUES (?, ?) "
                        + "ON DUPLICATE KEY UPDATE meta_value = VALUES(meta_value)",
                key, value == null ? "" : value);
    }

    private String meta(String key) {
        try {
            List<String> values = jdbc.queryForList(
                    "SELECT meta_value FROM knowledge_index_meta WHERE meta_key = ?",
                    String.class, key);
            return values.isEmpty() ? "" : values.get(0);
        } catch (Exception e) {
            return "";
        }
    }

    private Map<String, Object> parseProps(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String toJson(Map<String, Object> props) {
        try {
            return objectMapper.writeValueAsString(props == null ? Map.of() : props);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static List<String> splitAliases(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> aliases = new ArrayList<>();
        for (String alias : text.split(",")) {
            String trimmed = alias.trim();
            if (!trimmed.isEmpty() && !aliases.contains(trimmed)) {
                aliases.add(trimmed);
            }
        }
        return aliases;
    }

    private static Object[] concat(List<Object> left, List<Object> right) {
        List<Object> all = new ArrayList<>(left);
        all.addAll(right);
        return all.toArray();
    }

    private static String placeholders(int count) {
        StringBuilder sql = new StringBuilder();
        for (int i = 0; i < count; i++) {
            sql.append(i == 0 ? "?" : ", ?");
        }
        return sql.toString();
    }

    private static String documentHash(List<KnowledgeChunk> chunks) {
        StringBuilder text = new StringBuilder();
        for (KnowledgeChunk chunk : chunks) {
            text.append(KnowledgeGraphEdge.md5(chunk.text())).append('|');
        }
        return KnowledgeGraphEdge.md5(text.toString());
    }

    private static String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String blank(String text) {
        return text == null ? "" : text;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static int intOf(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static double doubleOf(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    /** 重建报告：节点/边数量、复用与重抽切片数、耗时、是否整体跳过 */
    public record BuildReport(int nodes, int edges, int reusedChunks, int extractedChunks,
                              long elapsedMs, boolean reused, String message) {
    }
}
