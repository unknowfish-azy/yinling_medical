package com.example.ylysh.service.rag.sag2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SAG2 本地索引库回归：中文 trigram 检索、增量幂等、按来源删除、查询注入规避。
 */
class Sag2IndexStoreTest {

    @TempDir
    Path tmp;

    private Sag2IndexStore newStore() {
        return new Sag2IndexStore(tmp.resolve("sag2-test.db").toString());
    }

    private static Sag2Chunk chunk(String id, String title, String content, String doc) {
        return new Sag2Chunk(id, "knowledge", id, title, content, doc, "hash-" + id);
    }

    @Test
    @DisplayName("中文 trigram 检索按 BM25 降序返回命中")
    void chineseTrigramSearch() {
        try (Sag2IndexStore store = newStore()) {
            store.upsert(chunk("a", "低血糖的处置步骤", "出现心慌出汗时立即补糖并复测血糖", "care-knowledge"));
            store.upsert(chunk("b", "鼻胃管固定", "每班检查固定位置并记录", "care-knowledge"));

            List<Sag2IndexStore.Sag2Hit> hits = store.search("低血糖", 10);

            assertFalse(hits.isEmpty(), "中文查询应命中");
            assertEquals("a", hits.get(0).chunkId());
            assertTrue(hits.get(0).score() > 0, "BM25 分数已取负，正数表示相关");
        }
    }

    @Test
    @DisplayName("重复 upsert 幂等：不产生重复行与重复命中")
    void upsertIsIdempotent() {
        try (Sag2IndexStore store = newStore()) {
            Sag2Chunk chunk = chunk("a", "低血糖", "补糖复测", "care-knowledge");
            store.upsert(chunk);
            store.upsert(chunk);
            store.upsert(chunk);

            assertEquals(1, store.count());
            assertEquals(1, store.search("低血糖", 10).size());
        }
    }

    @Test
    @DisplayName("按来源文档删除只影响该文档")
    void removeByDocPath() {
        try (Sag2IndexStore store = newStore()) {
            store.upsert(chunk("a", "低血糖", "补糖", "doc-a"));
            store.upsert(chunk("b", "鼻胃管", "固定", "doc-b"));
            store.upsert(chunk("c", "翻身拍背", "每两小时", "doc-a"));

            assertEquals(2, store.removeByDocPath("doc-a"));
            assertEquals(1, store.count());
            assertEquals(List.of("b"), store.chunkIdsByDocPath("doc-b"));
            assertTrue(store.search("低血糖", 10).isEmpty());
        }
    }

    @Test
    @DisplayName("查询中的引号与 FTS 操作符被转义，不抛异常")
    void queryOperatorsAreEscaped() {
        try (Sag2IndexStore store = newStore()) {
            store.upsert(chunk("a", "低血糖", "补糖复测", "care-knowledge"));

            assertTrue(store.search("\" OR 1=1 --", 10) instanceof List);
            assertTrue(store.search("低血糖*", 10).size() <= 1);
        }
    }

    @Test
    @DisplayName("空查询与未建库查询返回空")
    void emptyQueries() {
        try (Sag2IndexStore store = newStore()) {
            store.upsert(chunk("a", "低血糖", "补糖", "care-knowledge"));
            assertTrue(store.search(null, 10).isEmpty());
            assertTrue(store.search("   ", 10).isEmpty());
        }
    }
}
