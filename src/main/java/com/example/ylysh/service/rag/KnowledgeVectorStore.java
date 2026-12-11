package com.example.ylysh.service.rag;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 结构化知识库的向量存储层：父子切片入库、向量转换结果复用、语义 TopN 召回。
 * <p>
 * 链路：{@link CareKnowledgeService#childChunks()} 切出子块（标题 / 正文句窗 / 常见问法）→ 未变更的子块复用
 * 库里已有向量，新子块调用嵌入模型 → 结果写入 {@code knowledge_chunk_vector} → 内存副本供实时余弦检索。
 * 这样做到了「文档切片 / 向量转换 / 向量库存储」同一份数据的三段式落地，而不是各算各的。
 * <p>
 * 父子索引（Parent Document Retriever）：命中子块后按 {@code parent_key} 聚合，回填给生成模型的是父条目全文，
 * 避免「只召回半句话」。没有子块的存量父行仍旧直接参与检索，升级前后行为一致；
 * {@code care.rag.pdr.enabled=false} 时按一条目一切片建库，键与正文都不变。
 * <p>
 * 条目量为百级、子块为千级，用 MySQL 存 JSON 向量 + 进程内余弦排序即可满足延迟要求；
 * 换嵌入模型或正文变更后必须重建，重建由内容哈希自动识别。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeVectorStore {

    /** 单次嵌入批量：太大容易触发网关限流，太小往返次数多 */
    private static final int EMBED_BATCH = 16;

    private static final String TYPE_PARENT = "parent";
    private static final String TYPE_CHILD = "child";

    private final JdbcTemplate jdbc;
    private final LlmClientService llmClient;
    private final ObjectMapper objectMapper;
    private final CareKnowledgeService careKnowledgeService;

    @Value("${care.rag.auto-build:true}")
    private boolean autoBuild;

    /** 参与检索的子块（与 {@link #vectors} 一一对应） */
    private volatile List<RagChildChunk> children = List.of();
    private volatile List<double[]> vectors = List.of();
    /** 父条目键 → 全文，命中子块后按它回填 */
    private volatile Map<String, KnowledgeChunk> parents = Map.of();
    private volatile String embeddingModel = "";
    private volatile String documentHash = "";

    private final Object buildLock = new Object();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "knowledge-vector-build");
        thread.setDaemon(true);
        return thread;
    });

    @PostConstruct
    void init() {
        try {
            load();
        } catch (Exception e) {
            // 库表尚未迁移完成时不能拖垮启动，退化为纯关键词检索
            log.warn("知识库向量索引读取失败，将在检索时降级为关键词匹配：{}", e.getMessage());
        }
    }

    /**
     * 库为空时异步重建，避免首次查询承担 embedding 延迟。
     */
    @EventListener(ApplicationReadyEvent.class)
    void autoBuildIfAbsent() {
        if (!autoBuild || !children.isEmpty()) {
            return;
        }
        executor.submit(() -> {
            try {
                rebuild(careKnowledgeService.library());
            } catch (Exception e) {
                log.warn("知识库向量索引自动构建失败：{}", e.getMessage());
            }
        });
    }

    /** 库里是否已有可用向量 */
    public boolean ready() {
        return !children.isEmpty() && children.size() == vectors.size()
                && vectors.stream().anyMatch(vector -> vector != null && vector.length > 0);
    }

    /** 检索单元数量（子块数；未启用父子切分时等于条目数） */
    public int size() {
        return children.size();
    }

    /** 从库里把父条目、子块与向量读回内存；启动与重建后各一次 */
    public synchronized void load() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT chunk_key, chunk_type, parent_key, field, ordinal, title, content, category, source, "
                        + "issuer, reviewed_at, tags, evidence_level, embedding_model, vector_json, dim, content_hash "
                        + "FROM knowledge_chunk_vector ORDER BY id");
        List<KnowledgeChunk> rowChunks = new ArrayList<>();
        List<String> rowParentKeys = new ArrayList<>();
        List<String> rowFields = new ArrayList<>();
        List<Integer> rowOrdinals = new ArrayList<>();
        List<Boolean> rowIsParent = new ArrayList<>();
        List<double[]> rowVectors = new ArrayList<>();
        Map<String, KnowledgeChunk> parentMap = new LinkedHashMap<>();
        String model = "";
        for (Map<String, Object> row : rows) {
            KnowledgeChunk chunk = new KnowledgeChunk(
                    text(row.get("chunk_key")), text(row.get("title")), text(row.get("content")),
                    text(row.get("category")), text(row.get("source")), text(row.get("issuer")),
                    text(row.get("reviewed_at")),
                    splitTags(text(row.get("tags"))),
                    text(row.get("evidence_level")));
            String parentKey = text(row.get("parent_key"));
            if (parentKey.isEmpty()) {
                parentKey = chunk.key();
            }
            boolean parentRow = !TYPE_CHILD.equals(text(row.get("chunk_type")));
            if (parentRow) {
                parentMap.put(chunk.key(), chunk);
            }
            if (model.isEmpty()) {
                model = text(row.get("embedding_model"));
            }
            rowChunks.add(chunk);
            rowParentKeys.add(parentKey);
            rowFields.add(text(row.get("field")));
            rowOrdinals.add(intOf(row.get("ordinal")));
            rowIsParent.add(parentRow);
            rowVectors.add(parseVector(text(row.get("vector_json")), intOf(row.get("dim"))));
        }

        Set<String> splitParents = new LinkedHashSet<>();
        for (int i = 0; i < rowChunks.size(); i++) {
            if (!rowIsParent.get(i)) {
                splitParents.add(rowParentKeys.get(i));
            }
        }

        List<RagChildChunk> loadedChildren = new ArrayList<>();
        List<double[]> loadedVectors = new ArrayList<>();
        for (int i = 0; i < rowChunks.size(); i++) {
            // 已经有子块的父行不再参与检索，只用于回填全文；没有子块的存量父行保持可检索，升级后行为不变
            if (rowIsParent.get(i) && splitParents.contains(rowChunks.get(i).key())) {
                continue;
            }
            String field = rowFields.get(i).isEmpty() ? RagChildChunk.FIELD_BODY : rowFields.get(i);
            loadedChildren.add(new RagChildChunk(rowChunks.get(i), rowParentKeys.get(i), field, rowOrdinals.get(i)));
            loadedVectors.add(rowVectors.get(i));
        }
        this.parents = Map.copyOf(parentMap);
        this.children = List.copyOf(loadedChildren);
        this.vectors = List.copyOf(loadedVectors);
        this.embeddingModel = model;
        this.documentHash = meta("document_hash");
        log.info("知识库向量索引加载完成：父条目 {} 条，检索子块 {} 条，嵌入模型 {}",
                parents.size(), children.size(), model);
    }

    /**
     * 按文档当前内容重建索引：正文哈希未变的子块直接复用旧向量，只对新增/变更子块调嵌入。
     *
     * @return 构建报告（检索单元数、新算向量数、复用数、耗时）
     */
    public BuildReport rebuild(List<KnowledgeChunk> source) {
        synchronized (buildLock) {
            long start = System.currentTimeMillis();
            List<KnowledgeChunk> current = source == null ? List.of() : source;
            List<IndexRow> rows = indexRows(current);
            List<IndexRow> searchable = rows.stream().filter(IndexRow::searchable).toList();
            Map<String, String> existing = existingVectors();
            String model = llmClient.embeddingAvailable() ? llmClient.embeddingModelName() : "";
            String hash = documentHash(searchable);

            boolean reuseEnabled = !model.isEmpty() && model.equals(embeddingModel);
            List<IndexRow> embedRows = new ArrayList<>();
            int reused = 0;
            for (IndexRow row : searchable) {
                if (reuseEnabled && existing.containsKey(md5(row.embedText()))) {
                    reused++;
                } else {
                    embedRows.add(row);
                }
            }

            Map<String, double[]> computed = new LinkedHashMap<>();
            if (!embedRows.isEmpty() && llmClient.embeddingAvailable()) {
                for (int from = 0; from < embedRows.size(); from += EMBED_BATCH) {
                    List<IndexRow> batch = embedRows.subList(from,
                            Math.min(from + EMBED_BATCH, embedRows.size()));
                    List<String> texts = batch.stream().map(IndexRow::embedText).toList();
                    List<List<Double>> result = llmClient.embed(texts);
                    for (int i = 0; i < batch.size(); i++) {
                        if (i < result.size() && result.get(i) != null && !result.get(i).isEmpty()) {
                            computed.put(batch.get(i).chunk().key(), toArray(result.get(i)));
                        }
                    }
                }
            }

            writeAll(rows, existing, computed, model, reuseEnabled);
            deleteAbsent(rows);
            upsertMeta("document_hash", hash);
            upsertMeta("embedding_model", model);
            upsertMeta("built_at", String.valueOf(System.currentTimeMillis()));

            load();
            long elapsed = System.currentTimeMillis() - start;
            log.info("知识库向量索引重建完成：父条目 {}，检索子块 {}，新算 {}，复用 {}，耗时 {} ms",
                    current.size(), searchable.size(), computed.size(), reused, elapsed);
            return new BuildReport(searchable.size(), computed.size(), reused, elapsed, model,
                    llmClient.embeddingAvailable());
        }
    }

    /**
     * 把父条目展开成落库行：每个父条目一行（全文，不参与排序），有子块时再追加子块行。
     * 父子切分关闭或切分结果与父条目一一对应时，只写父行且父行可检索，存量向量全部复用。
     */
    private List<IndexRow> indexRows(List<KnowledgeChunk> parents) {
        List<RagChildChunk> children = expand(parents);
        Set<String> splitParents = new LinkedHashSet<>();
        for (RagChildChunk child : children) {
            if (!child.chunk().key().equals(child.parentKey())) {
                splitParents.add(child.parentKey());
            }
        }
        List<IndexRow> rows = new ArrayList<>();
        for (KnowledgeChunk parent : parents) {
            rows.add(new IndexRow(parent, parent.key(), TYPE_PARENT, "", 0,
                    splitParents.contains(parent.key()) ? "" : parent.text()));
        }
        for (RagChildChunk child : children) {
            if (splitParents.contains(child.parentKey())) {
                rows.add(new IndexRow(child.chunk(), child.parentKey(), TYPE_CHILD, child.field(),
                        child.ordinal(), child.text()));
            }
        }
        return rows;
    }

    /** 子块展开：优先用知识库的父子切分，失败或未注入时退化为一条目一切片，保证重建不中断 */
    private List<RagChildChunk> expand(List<KnowledgeChunk> parents) {
        if (careKnowledgeService == null) {
            return RagChildChunk.oneToOne(parents);
        }
        try {
            List<RagChildChunk> children = careKnowledgeService.childChunks(parents);
            return children.isEmpty() ? RagChildChunk.oneToOne(parents) : children;
        } catch (Exception e) {
            log.warn("父子切片失败，本次按一条目一切片建库：{}", e.getMessage());
            return RagChildChunk.oneToOne(parents);
        }
    }

    private void writeAll(List<IndexRow> all, Map<String, String> existing,
                          Map<String, double[]> computed, String model, boolean reuseEnabled) {
        String sql = "INSERT INTO knowledge_chunk_vector "
                + "(chunk_key, chunk_type, parent_key, field, ordinal, title, content, category, source, issuer, "
                + "reviewed_at, tags, evidence_level, content_hash, embedding_model, vector_json, dim) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE chunk_type = VALUES(chunk_type), parent_key = VALUES(parent_key), "
                + "field = VALUES(field), ordinal = VALUES(ordinal), title = VALUES(title), "
                + "content = VALUES(content), category = VALUES(category), source = VALUES(source), "
                + "issuer = VALUES(issuer), reviewed_at = VALUES(reviewed_at), tags = VALUES(tags), "
                + "evidence_level = VALUES(evidence_level), content_hash = VALUES(content_hash), "
                + "embedding_model = VALUES(embedding_model), vector_json = VALUES(vector_json), "
                + "dim = VALUES(dim)";
        for (IndexRow row : all) {
            KnowledgeChunk chunk = row.chunk();
            String contentHash = md5(row.searchable() ? row.embedText() : chunk.text());
            double[] vector = row.searchable() ? computed.get(chunk.key()) : null;
            String vectorJson = "";
            int dim = 0;
            if (row.searchable() && vector == null && reuseEnabled && existing.containsKey(contentHash)) {
                vectorJson = existing.get(contentHash);
                dim = parseDim(vectorJson);
            } else if (vector != null) {
                try {
                    vectorJson = objectMapper.writeValueAsString(vector);
                } catch (Exception e) {
                    log.warn("向量序列化失败：{}", e.getMessage());
                }
                dim = vector.length;
            }
            jdbc.update(sql, chunk.key(), row.chunkType(), row.parentKey(), row.field(), row.ordinal(),
                    chunk.title(), blank(chunk.content()),
                    blank(chunk.category()),
                    blank(chunk.source()), blank(chunk.issuer()), blank(chunk.reviewedAt()),
                    joinTags(chunk.tagsOrEmpty()), blank(chunk.evidenceLevel()), contentHash,
                    model, vectorJson, dim);
        }
    }

    private void deleteAbsent(List<IndexRow> keep) {
        if (keep.isEmpty()) {
            jdbc.update("DELETE FROM knowledge_chunk_vector");
            return;
        }
        StringBuilder sql = new StringBuilder("DELETE FROM knowledge_chunk_vector WHERE chunk_key NOT IN (");
        List<Object> args = new ArrayList<>();
        int index = 0;
        for (IndexRow row : keep) {
            sql.append(index++ == 0 ? "?" : ", ?");
            args.add(row.chunk().key());
        }
        sql.append(')');
        jdbc.update(sql.toString(), args.toArray());
    }

    /**
     * 语义召回 Top N：命中子块后按父条目聚合，同一父条目只保留相似度最高的子块，
     * 返回的是父条目全文（与升级前的切片语义一致）。向量缺失或维度不符时返回空，由调用方走关键词召回。
     */
    public List<ScoredChunk> search(double[] queryVector, int topN) {
        return searchDetailed(queryVector, topN).stream()
                .map(hit -> new ScoredChunk(hit.chunk(), hit.score()))
                .toList();
    }

    /**
     * 带命中明细的语义召回：除父条目外还给出命中的子块与字段，供检索链路观测「是靠标题、正文还是问法召回的」。
     */
    public List<RetrievedChunk> searchDetailed(double[] queryVector, int topN) {
        if (queryVector == null || queryVector.length == 0 || children.isEmpty()) {
            return List.of();
        }
        List<RetrievedChunk> scored = new ArrayList<>();
        for (int i = 0; i < children.size(); i++) {
            double[] vector = vectors.get(i);
            if (vector == null || vector.length != queryVector.length) {
                continue;
            }
            double similarity = cosine(queryVector, vector);
            if (similarity <= 0) {
                continue;
            }
            RagChildChunk child = children.get(i);
            KnowledgeChunk parent = parents.getOrDefault(child.parentKey(), child.chunk());
            scored.add(new RetrievedChunk(parent, child.chunk(), similarity, child.parentKey(), child.field()));
        }
        if (scored.isEmpty()) {
            return List.of();
        }
        scored.sort(Comparator.comparingDouble(RetrievedChunk::score).reversed());
        Map<String, RetrievedChunk> bestPerParent = new LinkedHashMap<>();
        for (RetrievedChunk hit : scored) {
            // 已按相似度降序，同一父条目第一次出现的即最高分
            bestPerParent.putIfAbsent(hit.parentKey(), hit);
        }
        List<RetrievedChunk> merged = new ArrayList<>(bestPerParent.values());
        int limit = Math.min(Math.max(topN, 1), merged.size());
        return List.copyOf(merged.subList(0, limit));
    }

    /** 仅测试用：绕过建库直接注入内存索引，用于验证检索排序逻辑 */
    void seed(List<KnowledgeChunk> seedChunks, List<double[]> seedVectors) {
        Map<String, KnowledgeChunk> seededParents = new LinkedHashMap<>();
        for (KnowledgeChunk chunk : seedChunks) {
            seededParents.put(chunk.key(), chunk);
        }
        this.children = RagChildChunk.oneToOne(seedChunks);
        this.vectors = List.copyOf(seedVectors);
        this.parents = Map.copyOf(seededParents);
        this.embeddingModel = "test";
    }

    /** 仅测试用：注入带父子关系的子块，用于验证父级聚合 */
    void seedChildren(List<RagChildChunk> seedChildren, List<double[]> seedVectors,
                      Map<String, KnowledgeChunk> seedParents) {
        this.children = List.copyOf(seedChildren);
        this.vectors = List.copyOf(seedVectors);
        this.parents = Map.copyOf(seedParents);
        this.embeddingModel = "test";
    }

    /** 索引自检信息：父条目数、检索子块数、嵌入模型、文档指纹、最近构建时间 */
    public Map<String, Object> stats() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("chunks", children.size());
        data.put("parents", parents.size());
        data.put("children", children.size());
        data.put("withVector", vectors.stream().filter(v -> v != null && v.length > 0).count());
        data.put("embeddingModel", embeddingModel);
        data.put("documentHash", documentHash);
        data.put("vectorReady", ready());
        data.put("builtAt", meta("built_at"));
        return data;
    }

    private Map<String, String> existingVectors() {
        Map<String, String> map = new HashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT content_hash, vector_json FROM knowledge_chunk_vector WHERE dim > 0");
        for (Map<String, Object> row : rows) {
            String hashValue = text(row.get("content_hash"));
            String json = text(row.get("vector_json"));
            if (!hashValue.isEmpty() && !json.isEmpty()) {
                map.put(hashValue, json);
            }
        }
        return map;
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

    private void upsertMeta(String key, String value) {
        jdbc.update("INSERT INTO knowledge_index_meta (meta_key, meta_value) VALUES (?, ?) "
                        + "ON DUPLICATE KEY UPDATE meta_value = VALUES(meta_value)",
                key, value == null ? "" : value);
    }

    private double[] parseVector(String json, int dim) {
        if (json == null || json.isEmpty()) {
            return new double[0];
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (!node.isArray() || node.size() == 0) {
                return new double[0];
            }
            double[] vector = new double[node.size()];
            for (int i = 0; i < node.size(); i++) {
                vector[i] = node.get(i).asDouble();
            }
            return vector;
        } catch (Exception e) {
            return new double[0];
        }
    }

    private int parseDim(String json) {
        if (json == null || json.isEmpty()) {
            return 0;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node.isArray() ? node.size() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private double[] toArray(List<Double> values) {
        double[] vector = new double[values.size()];
        for (int i = 0; i < values.size(); i++) {
            vector[i] = values.get(i) == null ? 0 : values.get(i);
        }
        return vector;
    }

    private double cosine(double[] left, double[] right) {
        if (left.length != right.length || left.length == 0) {
            return 0;
        }
        double dot = 0;
        double leftNorm = 0;
        double rightNorm = 0;
        for (int i = 0; i < left.length; i++) {
            dot += left[i] * right[i];
            leftNorm += left[i] * left[i];
            rightNorm += right[i] * right[i];
        }
        if (leftNorm == 0 || rightNorm == 0) {
            return 0;
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }

    private static String documentHash(List<IndexRow> rows) {
        StringBuilder text = new StringBuilder();
        for (IndexRow row : rows) {
            text.append(row.chunk().key()).append(':').append(md5(row.embedText())).append('|');
        }
        return md5(text.toString());
    }

    private static String md5(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            return HexFormat.of().formatHex(digest.digest(
                    (text == null ? "" : text).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }

    private static List<String> splitTags(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> tags = new ArrayList<>();
        for (String tag : text.split(",")) {
            String trimmed = tag.trim();
            if (!trimmed.isEmpty()) {
                tags.add(trimmed);
            }
        }
        return tags;
    }

    private static String joinTags(List<String> tags) {
        return tags == null || tags.isEmpty() ? "" : String.join(",", tags);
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

    /** 落库的一行：父行只存全文，子行存子块文本并参与检索 */
    private record IndexRow(KnowledgeChunk chunk, String parentKey, String chunkType, String field,
                            int ordinal, String embedText) {

        boolean searchable() {
            return !embedText.isEmpty();
        }
    }

    /** 一条切片及其语义相似度 */
    public record ScoredChunk(KnowledgeChunk chunk, double score) {
    }

    /** 一条命中明细：chunk 为回填用的父条目全文，child 为实际命中的子块 */
    public record RetrievedChunk(KnowledgeChunk chunk, KnowledgeChunk child, double score,
                                 String parentKey, String field) {
    }

    /** 重建报告 */
    public record BuildReport(int chunks, int embedded, int reused, long elapsedMs,
                              String embeddingModel, boolean vectorReady) {
    }
}
