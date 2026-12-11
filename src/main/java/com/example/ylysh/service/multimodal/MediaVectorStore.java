package com.example.ylysh.service.multimodal;

import com.example.ylysh.service.LlmClientService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多模态知识库的向量存储层：媒体切片入库、向量复用、语义 TopN 召回。
 * <p>
 * 与 {@code KnowledgeVectorStore} 结构同构，但<b>刻意用独立表</b> {@code knowledge_media_chunk}：
 * 文本侧重建索引时末尾会执行「删除所有不在当前文档里的行」，媒体切片一旦混进同一张表，
 * 每次文本重建都会被清空。独立表同时让「文本检索不受多模态影响」变成结构性保证，
 * 而不是靠调用顺序维持的巧合。
 * <p>
 * 向量复用口径与文本侧一致：{@code content_hash} 未变且嵌入模型未换，就直接复用库里已有向量，
 * 只对新增或变更的切片调嵌入接口——重新处理一个 30 分钟视频时不必把全部切片重算一遍。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaVectorStore {

    /** 单次嵌入批量：与文本侧保持一致，避免触发网关限流 */
    private static final int EMBED_BATCH = 16;

    private final JdbcTemplate jdbc;
    private final LlmClientService llmClient;
    private final ObjectMapper objectMapper;

    private volatile List<MediaChunk> chunks = List.of();
    private volatile List<double[]> vectors = List.of();
    private volatile String embeddingModel = "";

    private final Object writeLock = new Object();

    @PostConstruct
    void init() {
        try {
            load();
        } catch (Exception e) {
            // 库表尚未迁移完成时不能拖垮启动；媒体检索退化为不可用，文本链路不受影响
            log.warn("多模态向量索引读取失败，媒体检索将不可用：{}", e.getMessage());
        }
    }

    /** 库里是否已有可用向量 */
    public boolean ready() {
        return !chunks.isEmpty() && chunks.size() == vectors.size()
                && vectors.stream().anyMatch(vector -> vector.length > 0);
    }

    public int size() {
        return chunks.size();
    }

    /** 从库里把切片与向量读回内存；启动与每次写入后各一次 */
    public synchronized void load() {
        List<MediaChunk> loadedChunks = new ArrayList<>();
        List<double[]> loadedVectors = new ArrayList<>();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT chunk_key, asset_id, file_name, media_kind, locator, content, content_hash, "
                        + "embedding_model, vector_json, dim FROM knowledge_media_chunk ORDER BY id");
        String model = "";
        for (Map<String, Object> row : rows) {
            String vectorJson = text(row.get("vector_json"));
            loadedVectors.add(parseVector(vectorJson, intOf(row.get("dim"))));
            String rowModel = text(row.get("embedding_model"));
            if (model.isEmpty()) {
                model = rowModel;
            }
            loadedChunks.add(new MediaChunk(
                    text(row.get("chunk_key")),
                    longOrNull(row.get("asset_id")),
                    text(row.get("file_name")),
                    MediaKind.ofName(text(row.get("media_kind"))),
                    text(row.get("locator")),
                    text(row.get("content")),
                    text(row.get("content_hash"))));
        }
        this.chunks = List.copyOf(loadedChunks);
        this.vectors = List.copyOf(loadedVectors);
        this.embeddingModel = model;
        log.debug("多模态向量索引加载完成：{} 条，嵌入模型 {}", chunks.size(), model);
    }

    /**
     * 把一个资产的全部切片写入索引：内容未变的切片复用旧向量，并清掉该资产上次遗留的旧切片。
     * <p>
     * 「清旧」这一步不能省：重新处理后抽取文本可能变短，上次的尾部切片如果留在库里，
     * 就会召回已经不存在的视频片段，溯源指回一个错误的时间码。
     *
     * @param assetId 资产 ID
     * @param source  当前切片；为空时等价于 {@link #deleteAsset(Long)}
     * @return 入库报告（条数、新算向量数、复用数）
     */
    public IndexReport indexAsset(Long assetId, List<MediaChunk> source) {
        synchronized (writeLock) {
            List<MediaChunk> current = source == null ? List.of() : source.stream()
                    .filter(chunk -> chunk != null && !chunk.content().isBlank())
                    .toList();
            if (current.isEmpty()) {
                deleteAsset(assetId);
                return new IndexReport(0, 0, 0, llmClient.embeddingAvailable());
            }

            Map<String, String> existing = existingVectors();
            String model = llmClient.embeddingAvailable() ? llmClient.embeddingModelName() : "";
            boolean reuseEnabled = !model.isEmpty() && model.equals(embeddingModel);

            List<MediaChunk> embedChunks = new ArrayList<>();
            int reused = 0;
            for (MediaChunk chunk : current) {
                if (reuseEnabled && existing.containsKey(chunk.contentHash())) {
                    reused++;
                } else {
                    embedChunks.add(chunk);
                }
            }

            Map<MediaChunk, double[]> computed = new LinkedHashMap<>();
            if (!embedChunks.isEmpty() && llmClient.embeddingAvailable()) {
                for (int from = 0; from < embedChunks.size(); from += EMBED_BATCH) {
                    List<MediaChunk> batch = embedChunks.subList(from,
                            Math.min(from + EMBED_BATCH, embedChunks.size()));
                    List<String> texts = batch.stream().map(MediaChunk::text).toList();
                    List<List<Double>> result = llmClient.embed(texts);
                    for (int i = 0; i < batch.size(); i++) {
                        if (i < result.size() && result.get(i) != null && !result.get(i).isEmpty()) {
                            computed.put(batch.get(i), toArray(result.get(i)));
                        }
                    }
                }
            }

            writeAll(current, existing, computed, model, reuseEnabled);
            deleteStale(assetId, current);
            load();
            log.info("多模态切片入库完成：资产 {}，{} 条，新算 {}，复用 {}",
                    assetId, current.size(), computed.size(), reused);
            return new IndexReport(current.size(), computed.size(), reused, llmClient.embeddingAvailable());
        }
    }

    /** 删除一个资产的全部切片；资产删除与重新处理前清空都用它 */
    public void deleteAsset(Long assetId) {
        if (assetId == null) {
            return;
        }
        synchronized (writeLock) {
            jdbc.update("DELETE FROM knowledge_media_chunk WHERE asset_id = ?", assetId);
            load();
        }
    }

    /** 语义召回 Top N：余弦相似度降序；向量缺失或维度不符时跳过，调用方据此判定是否降级 */
    public List<ScoredMediaChunk> search(double[] queryVector, int topN) {
        if (queryVector == null || queryVector.length == 0 || chunks.isEmpty()) {
            return List.of();
        }
        List<ScoredMediaChunk> scored = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            double[] vector = vectors.get(i);
            if (vector == null || vector.length != queryVector.length) {
                continue;
            }
            double similarity = cosine(queryVector, vector);
            if (similarity > 0) {
                scored.add(new ScoredMediaChunk(chunks.get(i), similarity));
            }
        }
        if (scored.isEmpty()) {
            return List.of();
        }
        scored.sort(Comparator.comparingDouble(ScoredMediaChunk::score).reversed());
        int limit = Math.min(Math.max(topN, 1), scored.size());
        return List.copyOf(scored.subList(0, limit));
    }

    /** 仅测试用：绕过入库直接注入内存索引，用于验证检索排序逻辑 */
    void seed(List<MediaChunk> seedChunks, List<double[]> seedVectors) {
        this.chunks = List.copyOf(seedChunks);
        this.vectors = List.copyOf(seedVectors);
        this.embeddingModel = "test";
    }

    /** 索引自检信息：条数、带向量的条数、嵌入模型、是否就绪 */
    public Map<String, Object> stats() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("chunks", chunks.size());
        data.put("withVector", vectors.stream().filter(v -> v != null && v.length > 0).count());
        data.put("embeddingModel", embeddingModel);
        data.put("vectorReady", ready());
        return data;
    }

    private void writeAll(List<MediaChunk> all, Map<String, String> existing,
                          Map<MediaChunk, double[]> computed, String model, boolean reuseEnabled) {
        String sql = "INSERT INTO knowledge_media_chunk "
                + "(chunk_key, asset_id, file_name, media_kind, locator, content, content_hash, "
                + "embedding_model, vector_json, dim) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE asset_id = VALUES(asset_id), file_name = VALUES(file_name), "
                + "media_kind = VALUES(media_kind), locator = VALUES(locator), content = VALUES(content), "
                + "content_hash = VALUES(content_hash), embedding_model = VALUES(embedding_model), "
                + "vector_json = VALUES(vector_json), dim = VALUES(dim)";
        for (MediaChunk chunk : all) {
            String contentHash = chunk.contentHash().isEmpty()
                    ? MediaFiles.md5(chunk.text()) : chunk.contentHash();
            double[] vector = computed.get(chunk);
            String vectorJson = "";
            int dim = 0;
            if (vector == null && reuseEnabled && existing.containsKey(contentHash)) {
                vectorJson = existing.get(contentHash);
                dim = parseDim(vectorJson);
            } else if (vector != null) {
                try {
                    vectorJson = objectMapper.writeValueAsString(vector);
                } catch (Exception e) {
                    log.warn("媒体向量序列化失败：{}", e.getMessage());
                }
                dim = vector.length;
            }
            jdbc.update(sql, chunk.key(), chunk.assetId(), chunk.fileName(),
                    chunk.kind() == null ? "" : chunk.kind().name(), chunk.locator(), chunk.content(),
                    contentHash, model, vectorJson, dim);
        }
    }

    /** 删除该资产本次未产出的旧切片；切片键带资产前缀，删除范围天然限定在本资产内 */
    private void deleteStale(Long assetId, List<MediaChunk> keep) {
        if (assetId == null || keep.isEmpty()) {
            return;
        }
        StringBuilder sql = new StringBuilder(
                "DELETE FROM knowledge_media_chunk WHERE asset_id = ? AND chunk_key NOT IN (");
        List<Object> args = new ArrayList<>();
        args.add(assetId);
        for (int i = 0; i < keep.size(); i++) {
            sql.append(i == 0 ? "?" : ", ?");
            args.add(keep.get(i).key());
        }
        sql.append(')');
        jdbc.update(sql.toString(), args.toArray());
    }

    private Map<String, String> existingVectors() {
        Map<String, String> map = new HashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT content_hash, vector_json FROM knowledge_media_chunk WHERE dim > 0");
        for (Map<String, Object> row : rows) {
            String hashValue = text(row.get("content_hash"));
            String json = text(row.get("vector_json"));
            if (!hashValue.isEmpty() && !json.isEmpty()) {
                map.put(hashValue, json);
            }
        }
        return map;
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

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static int intOf(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static Long longOrNull(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    /** 一条媒体切片及其语义相似度 */
    public record ScoredMediaChunk(MediaChunk chunk, double score) {
    }

    /** 入库报告 */
    public record IndexReport(int chunks, int embedded, int reused, boolean vectorReady) {
    }
}
