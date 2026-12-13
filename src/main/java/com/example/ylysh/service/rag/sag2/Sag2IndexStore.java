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
import java.util.List;

/**
 * SAG2 本地索引库：SQLite + FTS5（trigram 分词，中文友好）。
 * <p>
 * 单写多读：所有写操作串行化，读操作走 {@code wm=wal} 快照，避免建库与查询互相阻塞。
 * 库文件由 {@link Sag2IndexBuilder} 维护，本类只负责落盘与检索。
 */
@Slf4j
public class Sag2IndexStore implements AutoCloseable {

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
     * <p>查询词按空白切分后逐个加引号，避免 FTS5 操作符注入；无有效词时返回空列表。</p>
     */
    public synchronized List<Sag2Hit> search(String query, int limit) {
        String match = toMatchQuery(query);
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
            ps.setInt(2, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    hits.add(new Sag2Hit(
                            rs.getString("chunk_id"),
                            rs.getString("title"),
                            rs.getString("content"),
                            rs.getString("source_id"),
                            rs.getString("doc_path"),
                            rs.getDouble("score")));
                }
            }
            return hits;
        } catch (SQLException e) {
            log.warn("SAG2 BM25 检索失败，返回空结果：query={} err={}", query, e.getMessage());
            return List.of();
        }
    }

    /** 把用户问题转成 FTS5 MATCH 表达式：逐词加引号，规避操作符与引号注入 */
    private static String toMatchQuery(String query) {
        if (query == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String term : query.trim().split("\\s+")) {
            String cleaned = term.replace("\"", "").trim();
            if (cleaned.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append('"').append(cleaned).append('"');
        }
        return sb.toString();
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
