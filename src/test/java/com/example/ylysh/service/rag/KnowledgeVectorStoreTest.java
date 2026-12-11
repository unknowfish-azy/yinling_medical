package com.example.ylysh.service.rag;

import com.example.ylysh.service.knowledge.KnowledgeChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 向量库检索回归：语义召回按余弦相似度降序，维度不一致的脏数据要跳过。
 */
class KnowledgeVectorStoreTest {

    private KnowledgeVectorStore store;

    @BeforeEach
    void setUp() {
        store = new KnowledgeVectorStore(null, null, null, null);
    }

    private static KnowledgeChunk chunk(String title) {
        return new KnowledgeChunk(title, title, "正文", "", "来源", "机构", "2026-11-05",
                List.of(), "A");
    }

    @Test
    @DisplayName("语义召回返回最相似的切片并带相似度")
    void returnsMostSimilarChunkFirst() {
        store.seed(List.of(chunk("鼻胃管固定"), chunk("翻身拍背")),
                List.of(new double[]{1, 0}, new double[]{0, 1}));

        List<KnowledgeVectorStore.ScoredChunk> hits = store.search(new double[]{0.9, 0.1}, 2);

        assertEquals(2, hits.size());
        assertEquals("鼻胃管固定", hits.get(0).chunk().title());
        assertTrue(hits.get(0).score() > hits.get(1).score());
        assertTrue(store.ready());
    }

    @Test
    @DisplayName("维度不一致的向量跳过，空查询返回空")
    void skipsMismatchedAndEmptyQueries() {
        store.seed(List.of(chunk("鼻胃管固定")), List.of(new double[]{1, 0, 0}));

        assertTrue(store.search(new double[]{1, 0}, 3).isEmpty());
        assertTrue(store.search(new double[0], 3).isEmpty());
        assertTrue(store.search(null, 3).isEmpty());
    }

    @Test
    @DisplayName("向量全为空时判定为未就绪，检索退化为关键词")
    void notReadyWithoutVectors() {
        store.seed(List.of(chunk("鼻胃管固定")), List.of(new double[0]));
        assertFalse(store.ready());
        assertTrue(store.search(new double[]{1, 0}, 3).isEmpty());
    }
}
