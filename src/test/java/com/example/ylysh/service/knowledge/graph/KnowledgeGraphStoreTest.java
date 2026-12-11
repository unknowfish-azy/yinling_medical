package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 图存储的增量构建口径：文档/抽取器/词表均未变时跳过重建、内容变更只重抽该切片、
 * 条目移除清边、库表异常降级为空图。
 * <p>
 * 用 {@link JdbcTemplate} 子类 + 内存假表替代真实 MySQL：SQL 语句仍走生产代码，
 * 避免 mock 可变参数重载时匹配不到方法导致的假失败。
 */
class KnowledgeGraphStoreTest {

    private CareKnowledgeService knowledge;
    private LlmGraphEnricher enricher;
    private FakeJdbc jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new FakeJdbc();
        knowledge = mock(CareKnowledgeService.class);
        enricher = mock(LlmGraphEnricher.class);
        when(knowledge.lexiconSnapshot()).thenReturn(KnowledgeLexicon.defaults());
        when(enricher.available()).thenReturn(false);
    }

    private KnowledgeGraphStore newStore() {
        return new KnowledgeGraphStore(jdbc, new ObjectMapper(), knowledge, enricher);
    }

    private static KnowledgeChunk chunk(String title, String content) {
        return new KnowledgeChunk(title, title, content, "用药安全", "《指南》", "医学会",
                "2026-01-01", List.of("出血", "抗凝"), "B");
    }

    @Test
    @DisplayName("增量重建：文档、抽取器与词表都未变时直接跳过，返回 reused=true")
    void rebuildSkipsWhenNothingChanged() {
        KnowledgeGraphStore store = newStore();
        List<KnowledgeChunk> chunks = List.of(
                chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。"),
                chunk("阿司匹林与胃出血", "阿司匹林可能引起黑便，出现黑便要停药就医。"));

        KnowledgeGraphStore.BuildReport first = store.rebuild(chunks);
        KnowledgeGraphStore.BuildReport second = store.rebuild(chunks);

        assertFalse(first.reused());
        assertTrue(first.nodes() > 0, "首次构建应有节点：" + first.message());
        assertTrue(second.reused(), "三者未变时应跳过重建：" + second.message());
        assertEquals(0, second.extractedChunks());
        assertTrue(store.ready());
    }

    @Test
    @DisplayName("内容变更：只重抽变更切片，未变切片复用旧边")
    void changedChunkOnlyReextractsThatChunk() {
        KnowledgeGraphStore store = newStore();
        KnowledgeChunk stable = chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。");
        KnowledgeChunk changed = chunk("阿司匹林与胃出血", "阿司匹林可能引起黑便。");
        store.rebuild(List.of(stable, changed));

        KnowledgeGraphStore.BuildReport report = store.rebuild(List.of(stable,
                chunk("阿司匹林与胃出血", "阿司匹林可能引起黑便，出现黑便要停药就医。")));

        assertFalse(report.reused());
        assertEquals(1, report.reusedChunks(), "未变切片应复用旧边");
        assertEquals(1, report.extractedChunks(), "只重抽变更的那一条");
    }

    @Test
    @DisplayName("条目移除：删除对应切片节点与全部关联边")
    void removedChunkIsCleanedUp() {
        KnowledgeGraphStore store = newStore();
        KnowledgeChunk keep = chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。");
        KnowledgeChunk removed = chunk("阿司匹林与胃出血", "阿司匹林可能引起黑便，出现黑便要停药就医。");
        store.rebuild(List.of(keep, removed));

        store.rebuild(List.of(keep));

        assertNull(store.graph().chunk(removed.title()), "已下线条目不应留在图里");
        assertTrue(store.graph().edges().stream().noneMatch(edge ->
                        edge.chunkKey().equals(removed.title())
                                || edge.fromKey().contains(removed.title())
                                || edge.toKey().contains(removed.title())),
                "已下线条目的关联边必须清掉");
        assertNotNull(store.graph().chunk(keep.title()));
    }

    @Test
    @DisplayName("库表异常：重建返回失败报告，不抛异常，图保持为空（降级）")
    void failureDegradesToEmptyGraph() {
        FakeJdbc broken = new FakeJdbc();
        broken.failure = "table missing";
        KnowledgeGraphStore store = new KnowledgeGraphStore(broken, new ObjectMapper(), knowledge,
                enricher);

        KnowledgeGraphStore.BuildReport report = store.rebuild(List.of(
                chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。")));

        assertTrue(report.message().startsWith("重建失败"), report.message());
        assertFalse(store.ready());
        assertTrue(store.graph().empty());
    }

    @Test
    @DisplayName("空知识库：清空图与元数据，返回清空提示")
    void emptyLibraryClearsGraph() {
        KnowledgeGraphStore store = newStore();
        store.rebuild(List.of(chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。")));

        KnowledgeGraphStore.BuildReport report = store.rebuild(List.of());

        assertEquals(0, report.nodes());
        assertTrue(report.message().contains("清空"), report.message());
        assertFalse(store.ready());
    }

    @Test
    @DisplayName("自检指标：stats 暴露节点/边数量、版本与就绪状态")
    void statsExposeVersionAndReady() {
        KnowledgeGraphStore store = newStore();
        store.rebuild(List.of(chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。")));

        Map<String, Object> stats = store.stats();

        assertEquals(true, stats.get("ready"));
        assertEquals(KnowledgeGraphExtractor.VERSION, stats.get("currentExtractVersion"));
        assertTrue(((Number) stats.get("nodes")).intValue() > 0);
        assertTrue(stats.containsKey("byRelation"));
    }

    @Test
    @DisplayName("关闭开关：enabled=false 时重建直接复用，不触碰库表")
    void disabledStoreDoesNothing() {
        KnowledgeGraphStore store = newStore();
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enabled", false);

        KnowledgeGraphStore.BuildReport report = store.rebuild(List.of(
                chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。")));

        assertTrue(report.reused());
        assertTrue(store.graph().empty());
        assertTrue(jdbc.statements.isEmpty(), "关闭时不应执行任何 SQL");
    }

    /** 内存假表：只实现 store 用到的语句，行为与 MySQL 语义保持一致 */
    private static final class FakeJdbc extends JdbcTemplate {

        private final Map<String, Map<String, Object>> nodeRows = new LinkedHashMap<>();
        private final Map<String, Map<String, Object>> edgeRows = new LinkedHashMap<>();
        private final Map<String, String> metaRows = new LinkedHashMap<>();
        private final List<String> statements = new ArrayList<>();
        private String failure;

        private void failIfNeeded() {
            if (failure != null) {
                throw new IllegalStateException(failure);
            }
        }

        @Override
        public int update(String sql) {
            return handleUpdate(sql, new Object[0]);
        }

        @Override
        public int update(String sql, Object... args) {
            return handleUpdate(sql, args == null ? new Object[0] : args);
        }

        private int handleUpdate(String sql, Object[] args) {
            failIfNeeded();
            statements.add(sql);
            if (sql.startsWith("DELETE FROM knowledge_graph_node")) {
                nodeRows.clear();
                return 1;
            }
            if (sql.startsWith("DELETE FROM knowledge_graph_edge WHERE chunk_key IN")) {
                List<String> stale = texts(args);
                edgeRows.values().removeIf(row -> stale.contains(String.valueOf(row.get("chunk_key"))));
                return stale.size();
            }
            if (sql.startsWith("DELETE FROM knowledge_graph_edge WHERE from_key IN")) {
                List<String> stale = texts(args);
                edgeRows.values().removeIf(row -> stale.contains(String.valueOf(row.get("from_key")))
                        || stale.contains(String.valueOf(row.get("to_key"))));
                return stale.size();
            }
            if (sql.startsWith("DELETE FROM knowledge_graph_edge")) {
                edgeRows.clear();
                return 1;
            }
            if (sql.startsWith("INSERT INTO knowledge_index_meta") && args.length >= 2) {
                metaRows.put(String.valueOf(args[0]), String.valueOf(args[1]));
                return 1;
            }
            return 0;
        }

        @Override
        public int[] batchUpdate(String sql, List<Object[]> batchArgs) {
            failIfNeeded();
            statements.add(sql);
            if (sql.startsWith("INSERT INTO knowledge_graph_node")) {
                for (Object[] row : batchArgs) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("node_key", row[0]);
                    map.put("node_type", row[1]);
                    map.put("name", row[2]);
                    map.put("category", row[3]);
                    map.put("aliases", row[4]);
                    map.put("props_json", row[5]);
                    map.put("content_hash", row[6]);
                    nodeRows.put(String.valueOf(row[0]), map);
                }
            } else if (sql.startsWith("INSERT INTO knowledge_graph_edge")) {
                for (Object[] row : batchArgs) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("edge_key", row[0]);
                    map.put("from_key", row[1]);
                    map.put("to_key", row[2]);
                    map.put("relation", row[3]);
                    map.put("weight", row[4]);
                    map.put("chunk_key", row[5]);
                    map.put("snippet", row[6]);
                    map.put("offset_start", row[7]);
                    map.put("offset_end", row[8]);
                    map.put("content_hash", row[9]);
                    map.put("props_json", row[10]);
                    edgeRows.put(String.valueOf(row[0]), map);
                }
            }
            return new int[batchArgs.size()];
        }

        @Override
        public List<Map<String, Object>> queryForList(String sql) {
            failIfNeeded();
            if (sql.contains("FROM knowledge_graph_node WHERE node_type = 'CHUNK'")) {
                List<Map<String, Object>> result = new ArrayList<>();
                for (Map<String, Object> row : nodeRows.values()) {
                    if ("CHUNK".equals(row.get("node_type"))) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("node_key", row.get("node_key"));
                        item.put("content_hash", row.get("content_hash"));
                        result.add(item);
                    }
                }
                return result;
            }
            if (sql.contains("FROM knowledge_graph_node")) {
                return new ArrayList<>(nodeRows.values());
            }
            if (sql.contains("FROM knowledge_graph_edge")) {
                return new ArrayList<>(edgeRows.values());
            }
            return List.of();
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> elementType) {
            failIfNeeded();
            return List.of();
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
            failIfNeeded();
            if (args != null && args.length > 0) {
                String value = metaRows.get(String.valueOf(args[0]));
                if (value != null) {
                    return List.of(elementType.cast(value));
                }
            }
            return List.of();
        }

        private static List<String> texts(Object[] args) {
            List<String> values = new ArrayList<>(args.length);
            for (Object arg : args) {
                values.add(String.valueOf(arg));
            }
            return values;
        }
    }
}
