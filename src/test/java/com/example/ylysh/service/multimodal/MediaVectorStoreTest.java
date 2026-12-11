package com.example.ylysh.service.multimodal;

import com.example.ylysh.service.LlmClientService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 媒体向量库：语义召回的排序与降级判定。
 * <p>
 * 用包级 {@code seed()} 直接注入内存索引，把「排序对不对」与「数据库写入对不对」分开验证——
 * 后者由 Flyway 迁移与集成链路覆盖，这里只关心召回语义。
 */
class MediaVectorStoreTest {

    private MediaVectorStore store;

    @BeforeEach
    void setUp() {
        store = new MediaVectorStore(mock(JdbcTemplate.class), mock(LlmClientService.class),
                new ObjectMapper());
    }

    private static MediaChunk chunk(String key, String fileName, String locator, String content) {
        return MediaChunk.of(key, 1L, fileName, MediaKind.VIDEO, locator, content);
    }

    @Test
    @DisplayName("余弦排序：与查询向量最接近的切片排第一")
    void resultsAreSortedByCosineSimilarity() {
        store.seed(List.of(
                        chunk("media-1#0", "甲.mp4", "00:00 画面", "术后饮食指导"),
                        chunk("media-1#1", "乙.mp4", "00:05 画面", "清淡易消化"),
                        chunk("media-1#2", "丙.mp4", "00:10 画面", "伤口换药")),
                List.of(new double[]{1, 0, 0}, new double[]{0.1, 0.9, 0}, new double[]{0.9, 0.1, 0}));

        List<MediaVectorStore.ScoredMediaChunk> hits = store.search(new double[]{1, 0, 0}, 3);

        assertEquals(3, hits.size());
        assertEquals("media-1#0", hits.get(0).chunk().key());
        assertEquals("media-1#2", hits.get(1).chunk().key());
        assertEquals("media-1#1", hits.get(2).chunk().key());
        assertTrue(hits.get(0).score() > hits.get(1).score());
        assertTrue(hits.get(1).score() > hits.get(2).score());
    }

    @Test
    @DisplayName("topN 截断：只返回请求的条数，排序不受影响")
    void topNIsRespected() {
        store.seed(List.of(
                        chunk("media-1#0", "甲.mp4", "00:00 画面", "甲"),
                        chunk("media-1#1", "乙.mp4", "00:05 画面", "乙"),
                        chunk("media-1#2", "丙.mp4", "00:10 画面", "丙")),
                List.of(new double[]{1, 0}, new double[]{0.8, 0.2}, new double[]{0.6, 0.4}));

        List<MediaVectorStore.ScoredMediaChunk> hits = store.search(new double[]{1, 0}, 2);

        assertEquals(2, hits.size());
        assertEquals("media-1#0", hits.get(0).chunk().key());
        assertEquals("media-1#1", hits.get(1).chunk().key());
    }

    @Test
    @DisplayName("维度不符的切片直接跳过：换过嵌入模型后旧向量不应参与打分")
    void mismatchedDimensionIsSkipped() {
        store.seed(List.of(
                        chunk("media-1#0", "旧模型.mp4", "00:00 画面", "旧向量"),
                        chunk("media-1#1", "新模型.mp4", "00:05 画面", "新向量")),
                List.of(new double[]{1, 0}, new double[]{1, 0, 0}));

        List<MediaVectorStore.ScoredMediaChunk> hits = store.search(new double[]{1, 0, 0}, 5);

        assertEquals(1, hits.size());
        assertEquals("media-1#1", hits.get(0).chunk().key());
    }

    @Test
    @DisplayName("没有向量的切片不参与召回：embedding 不可用时媒体检索整体降级")
    void chunksWithoutVectorAreSkipped() {
        store.seed(List.of(chunk("media-1#0", "无向量.mp4", "00:00 画面", "内容")),
                List.of(new double[0]));

        assertTrue(store.search(new double[]{1, 0}, 5).isEmpty());
        assertFalse(store.ready(), "全部切片都没有向量时库不可用");
    }

    @Test
    @DisplayName("非正相似度不返回：方向相反的切片是噪声，不该进上下文")
    void nonPositiveSimilarityIsFiltered() {
        store.seed(List.of(
                        chunk("media-1#0", "相关.mp4", "00:00 画面", "相关"),
                        chunk("media-1#1", "无关.mp4", "00:05 画面", "无关")),
                List.of(new double[]{1, 0}, new double[]{-1, 0}));

        List<MediaVectorStore.ScoredMediaChunk> hits = store.search(new double[]{1, 0}, 5);

        assertEquals(1, hits.size());
        assertEquals("media-1#0", hits.get(0).chunk().key());
    }

    @Test
    @DisplayName("零向量不产生虚假高分：归一化分母为 0 时相似度记 0")
    void zeroVectorYieldsNoScore() {
        store.seed(List.of(chunk("media-1#0", "零向量.mp4", "00:00 画面", "内容")),
                List.of(new double[]{0, 0}));

        assertTrue(store.search(new double[]{1, 0}, 5).isEmpty());
    }

    @Test
    @DisplayName("空库与非法入参：返回空列表而不是抛异常，文本问答不受影响")
    void emptyStoreAndInvalidInputAreSafe() {
        assertTrue(store.search(new double[]{1, 0}, 5).isEmpty());
        assertFalse(store.ready());

        store.seed(List.of(chunk("media-1#0", "甲.mp4", "00:00 画面", "内容")),
                List.of(new double[]{1, 0}));
        assertTrue(store.search(null, 5).isEmpty());
        assertTrue(store.search(new double[0], 5).isEmpty());
    }

    @Test
    @DisplayName("ready()：有切片且至少一条带向量才算就绪")
    void readyReflectsUsableVectors() {
        assertFalse(store.ready(), "空库未就绪");

        store.seed(List.of(chunk("media-1#0", "甲.mp4", "00:00 画面", "内容")),
                List.of(new double[]{1, 0}));
        assertTrue(store.ready());
        assertEquals(1, store.size());
    }

    @Test
    @DisplayName("stats()：条数、带向量条数、模型与就绪状态，供管理端自检")
    void statsExposeIndexHealth() {
        store.seed(List.of(
                        chunk("media-1#0", "甲.mp4", "00:00 画面", "甲"),
                        chunk("media-1#1", "乙.mp4", "00:05 画面", "乙")),
                List.of(new double[]{1, 0}, new double[0]));

        Map<String, Object> stats = store.stats();

        assertEquals(2, stats.get("chunks"));
        assertEquals(1L, stats.get("withVector"));
        assertEquals("test", stats.get("embeddingModel"));
        assertEquals(true, stats.get("vectorReady"));
    }
}
