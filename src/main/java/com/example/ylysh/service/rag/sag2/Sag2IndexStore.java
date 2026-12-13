package com.example.ylysh.service.rag.sag2;

import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SAG2 本地索引库：SQLite + FTS5（trigram 分词，中文友好）。
 * <p>
 * 单写多读：所有写操作串行化，读操作走 {@code wm=wal} 快照，避免建库与查询互相阻塞。
 * 库文件由 {@link Sag2IndexBuilder} 维护，本类只负责落盘与检索。
 * <p>
 * 检索用「三元组 BM25 主召回 + 二元组补召回 + 单字兜底」三层混合：trigram 对两字词与换序表述
 * 天然漏召回，补召回层用子串命中把这类候选捞回来，实现见 {@link Sag2LexicalQuery}。
 */
@Slf4j
public class Sag2IndexStore implements AutoCloseable {

    /** 二元组补召回的单分：明显低于三元组主召回，只在主召回弱命中时补位 */
    private static final double BIGRAM_SCORE = 0.2;
    /** 单字兜底单分 */
    private static final double CHAR_SCORE = 0.05;

    private static final String SOURCE_KNOWLEDGE = "knowledge";

    private final String path;
    private final Connection connection;

    public Sag2IndexStore(String path) {
        this.path = path;
        this.connection = open(path);
        initSchema();
    }

    private static Connection open(String path) {
        try {
            File file = new File(path);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IllegalStateException("无法创建 SAG2 索引目录：" + parent);
            }
            Connection conn = DriverManager.getConnection("jdbc:sqlite:" + path);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("PRAGMA busy_timeout=5000");
            }
            return conn;
        } catch (SQLException e) {
            throw new IllegalStateException("打开 SAG2 索引库失败：" + path, e);
        }
    }

    private void initSchema() {
        try (Statement st = connection.createStatement()) {
            st.execute("""
                    CREATE TABLE IF NOT EXISTS sag2_chunk (
                      chunk_id      TEXT PRIMARY KEY,
                      source_type   TEXT NOT NULL,
                      source_id     TEXT NOT NULL,
                      title         TEXT,
                      content       TEXT NOT NULL,
                      doc_path      TEXT,
                      content_hash  TEXT,
                      token_count   INTEGER,
                      version       INTEGER NOT NULL DEFAULT 1,
                      updated_at    INTEGER NOT NULL
                    )""");
            st.execute("CREATE INDEX IF NOT EXISTS idx_sag2_chunk_source ON sag2_chunk(source_type, source_id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_sag2_chunk_doc ON sag2_chunk(doc_path)");
            // trigram：中文按三元组切分，无需外部分词器；单字/二元查询同样可命中
            st.execute("""
                    CREATE VIRTUAL TABLE IF NOT EXISTS sag2_fts USING fts5(
                      chunk_id UNINDEXED,
                      title,
                      content,
                      tokenize='trigram'
                    )""");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS sag2_meta (
                      key   TEXT PRIMARY KEY,
                      value TEXT
                    )""");
        } catch (SQLException e) {
            throw new IllegalStateException("初始化 SAG2 索引表失败", e);
        }
    }

    public synchronized void clear() {
        try (Statement st = connection.createStatement()) {
            st.execute("DELETE FROM sag2_fts");
            st.execute("DELETE FROM sag2_chunk");
            st.execute("DELETE FROM sag2_meta");
        } catch (SQLException e) {
            throw new IllegalStateException("清空 SAG2 索引失败", e);
        }
    }

    public synchronized void upsert(Sag2Chunk chunk) {
        String sql = """
                INSERT INTO sag2_chunk
                  (chunk_id, source_type, source_id, title, content, doc_path, content_hash, token_count, version, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
                ON CONFLICT(chunk_id) DO UPDATE SET
                  source_type=excluded.source_type, source_id=excluded.source_id, title=excluded.title,
                  content=excluded.content, doc_path=excluded.doc_path, content_hash=excluded.content_hash,
                  token_count=excluded.token_count, version=sag2_chunk.version + 1, updated_at=excluded.updated_at
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, chunk.chunkId());
            ps.setString(2, chunk.sourceType());
            ps.setString(3, chunk.sourceId());
            ps.setString(4, chunk.title());
            ps.setString(5, chunk.content());
            ps.setString(6, chunk.docPath());
            ps.setString(7, chunk.contentHash());
            ps.setInt(8, chunk.tokenCount());
            ps.setLong(9, System.currentTimeMillis());
            ps.executeUpdate();
            // FTS 表没有唯一约束，先按 chunk_id 删除再插入，保证重复 upsert 不产生重复命中
            try (PreparedStatement del = connection.prepareStatement("DELETE FROM sag2_fts WHERE chunk_id = ?")) {
                del.setString(1, chunk.chunkId());
                del.executeUpdate();
            }
            try (PreparedStatement fts = connection.prepareStatement(
                    "INSERT INTO sag2_fts(chunk_id, title, content) VALUES (?, ?, ?)")) {
                fts.setString(1, chunk.chunkId());
                fts.setString(2, chunk.title());
                fts.setString(3, chunk.content());
                fts.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("写入 SAG2 索引失败：" + chunk.chunkId(), e);
        }
    }

    public synchronized int removeByDocPath(String docPath) {
        if (docPath == null || docPath.isBlank()) {
            return 0;
        }
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT chunk_id FROM sag2_chunk WHERE doc_path = ?")) {
            select.setString(1, docPath);
            List<String> ids = new ArrayList<>();
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getString(1));
                }
            }
            try (PreparedStatement delFts = connection.prepareStatement("DELETE FROM sag2_fts WHERE chunk_id = ?")) {
                for (String id : ids) {
                    delFts.setString(1, id);
                    delFts.addBatch();
                }
                delFts.executeBatch();
            }
            try (PreparedStatement del = connection.prepareStatement(
                    "DELETE FROM sag2_chunk WHERE doc_path = ?")) {
                del.setString(1, docPath);
                return del.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("删除 SAG2 索引失败：" + docPath, e);
        }
    }

    public synchronized int count() {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM sag2_chunk")) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            throw new IllegalStateException("统计 SAG2 索引失败", e);
        }
    }

    public synchronized int countByDocPath(String docPath) {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM sag2_chunk WHERE doc_path = ?")) {
            ps.setString(1, docPath);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("统计 SAG2 索引失败：" + docPath, e);
        }
    }

    public synchronized List<String> chunkIdsByDocPath(String docPath) {
        List<String> ids = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT chunk_id FROM sag2_chunk WHERE doc_path = ?")) {
            ps.setString(1, docPath);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getString(1));
                }
            }
            return ids;
        } catch (SQLException e) {
            throw new IllegalStateException("读取 SAG2 索引失败：" + docPath, e);
        }
    }

    public synchronized void setMeta(String key, String value) {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO sag2_meta(key, value) VALUES (?, ?) "
                        + "ON CONFLICT(key) DO UPDATE SET value=excluded.value")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("写入 SAG2 元信息失败：" + key, e);
        }
    }

    public synchronized String meta(String key) {
        try (PreparedStatement ps = connection.prepareStatement("SELECT value FROM sag2_meta WHERE key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取 SAG2 元信息失败：" + key, e);
        }
    }

    /**
     * BM25 检索：返回按相关度降序的命中（score 越大越好）。
     * <p>等价于单片段的 {@link #searchSegments(List, int)}。</p>
     */
    public synchronized List<Sag2Hit> search(String query, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        return searchSegments(List.of(query), limit);
    }

    /**
     * 多片段混合检索（问题 + 扩词）。
     * <p>片段分别切片后合并去重，避免拼接产生跨边界无效三元组：
     * </p>
     * <ol>
     *   <li>三元组 BM25 主召回（走原生 {@code bm25()} 排序）；</li>
     *   <li>二元组子串补召回（短词、换序表述），分数压在主召回之下；</li>
     *   <li>主召回完全为空时，单字兜底，保证两字以内的问题不至于空手。</li>
     * </ol>
     */
    public synchronized List<Sag2Hit> searchSegments(List<String> segments, int limit) {
        int max = Math.max(1, limit);
        if (segments == null || segments.isEmpty()) {
            return List.of();
        }
        List<String> normalized = new ArrayList<>();
        for (String segment : segments) {
            String text = Sag2LexicalQuery.normalize(segment);
            if (!text.isEmpty()) {
                normalized.add(text);
            }
        }
        if (normalized.isEmpty()) {
            return List.of();
        }

        Map<String, Sag2Hit> merged = new LinkedHashMap<>();
        List<String> shingles = Sag2LexicalQuery.gramsOf(normalized, 3, Sag2LexicalQuery.MAX_SHINGLES);
        double trigramMax = 0.0;
        if (!shingles.isEmpty()) {
            for (Sag2Hit hit : searchShingles(
                    Sag2LexicalQuery.matchExpression(normalized, Sag2LexicalQuery.MAX_SHINGLES), max)) {
                trigramMax = Math.max(trigramMax, hit.score());
                merged.putIfAbsent(hit.chunkId(), hit);
            }
        }
        // 补召回与主召回量纲不同（BM25 原始分常达两位数，子串命中仅 0~1），
        // 直接混合会让补召回几乎永远排不上号；按主召回最大分缩放，使「整串命中的补召回」能与最强三元组同量级。
        double channelScale = trigramMax > 0.0 ? trigramMax : 1.0;
        List<String> bigrams = Sag2LexicalQuery.gramsOf(normalized, 2, Sag2LexicalQuery.MAX_BIGRAMS);
        if (!bigrams.isEmpty()) {
            for (Sag2Hit hit : searchBySubstring(normalized, bigrams,
                    BIGRAM_SCORE * channelScale)) {
                merged.putIfAbsent(hit.chunkId(), hit);
            }
        }
        if (shingles.isEmpty()) {
            List<String> chars = Sag2LexicalQuery.gramsOf(normalized, 1, Sag2LexicalQuery.MAX_BIGRAMS);
            if (!chars.isEmpty()) {
                for (Sag2Hit hit : searchBySubstring(normalized, chars,
                        CHAR_SCORE * channelScale)) {
                    merged.putIfAbsent(hit.chunkId(), hit);
                }
            }
        }

        List<Sag2Hit> out = new ArrayList<>(merged.values());
        out.sort(Comparator.comparingDouble(Sag2Hit::score).reversed());
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    /** 三元组 BM25 主召回 */
    private List<Sag2Hit> searchShingles(String match, int limit) {
        if (match.isEmpty()) {
            return List.of();
        }
        List<Sag2Hit> hits = new ArrayList<>();
        String sql = """
                SELECT f.chunk_id, c.title, c.content, c.source_id, c.doc_path, -bm25(sag2_fts) AS score
                FROM sag2_fts f JOIN sag2_chunk c ON c.chunk_id = f.chunk_id
                WHERE sag2_fts MATCH ?
                ORDER BY score DESC
                LIMIT ?
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, match);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    hits.add(toHit(rs, rs.getDouble("score")));
                }
            }
            return hits;
        } catch (SQLException e) {
            log.warn("SAG2 三元组检索失败，返回空结果：err={}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 子串补召回：按给定 n 元组集合统计每个段落的命中比例打分。
     * <p>用 {@code instr(lower(...))} 而非 {@code LIKE}，避免 n 元组里的 {@code % / _} 改变语义。</p>
     */
    private List<Sag2Hit> searchBySubstring(List<String> segments, List<String> grams,
                                            double unitScore) {
        if (grams.isEmpty()) {
            return List.of();
        }
        StringBuilder where = new StringBuilder();
        for (String gram : grams) {
            if (where.length() > 0) {
                where.append(" OR ");
            }
            where.append("(instr(lower(c.title), lower(?)) > 0")
                    .append(" OR instr(lower(c.content), lower(?)) > 0)");
        }
        // 不在 SQL 侧排序或截断：通用 n 元组命中行数多，按命中数排序会让「命中多个通用词」的
        // 噪声段落盖过只含稀有 n 元组的相关段落；全量取回后由 Java 按命中比例打分。
        String sql = "SELECT c.chunk_id, c.title, c.content, c.source_id, c.doc_path"
                + " FROM sag2_chunk c WHERE " + where;
        List<Sag2Hit> hits = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            int index = 1;
            for (String gram : grams) {
                ps.setString(index++, gram);
                ps.setString(index++, gram);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String title = rs.getString("title");
                    String content = rs.getString("content");
                    int matched = 0;
                    for (String gram : grams) {
                        if (contains(title, gram) || contains(content, gram)) {
                            matched++;
                        }
                    }
                    if (matched > 0) {
                        hits.add(toHit(rs, unitScore * matched / grams.size()));
                    }
                }
            }
            return hits;
        } catch (SQLException e) {
            log.warn("SAG2 补召回失败，返回空结果：err={}", e.getMessage());
            return List.of();
        }
    }

    /** 忽略大小写的子串包含 */
    private static boolean contains(String text, String part) {
        return text != null && part != null && !part.isEmpty()
                && text.toLowerCase().contains(part.toLowerCase());
    }

    private static Sag2Hit toHit(ResultSet rs, double score) throws SQLException {
        return new Sag2Hit(
                rs.getString("chunk_id"),
                rs.getString("title"),
                rs.getString("content"),
                rs.getString("source_id"),
                rs.getString("doc_path"),
                score);
    }

    public static String sourceTypeKnowledge() {
        return SOURCE_KNOWLEDGE;
    }

    public String path() {
        return path;
    }

    @Override
    public synchronized void close() {
        try {
            connection.close();
        } catch (SQLException e) {
            log.warn("关闭 SAG2 索引库失败：{}", e.getMessage());
        }
    }

    /** BM25 命中：score 已取负，越大越相关 */
    public record Sag2Hit(String chunkId, String title, String content, String sourceId,
                          String docPath, double score) {
    }
}
