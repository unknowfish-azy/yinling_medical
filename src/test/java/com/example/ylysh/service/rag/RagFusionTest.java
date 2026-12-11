package com.example.ylysh.service.rag;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RRF 融合回归：只看名次不看原始分，多路都靠前的条目必须排前面；融合不改写命中内容。
 */
class RagFusionTest {

    private static Map<String, Object> hit(String title, boolean exact) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", title);
        hit.put("content", title + " 正文");
        hit.put("exact", exact);
        hit.put("chunkKey", title);
        return hit;
    }

    private static List<String> titles(List<Map<String, Object>> hits) {
        return hits.stream().map(hit -> String.valueOf(hit.get("title"))).toList();
    }

    @Test
    @DisplayName("两路都靠前的条目排第一：RRF 累加名次分，而不是取单路最高分")
    void ranksItemHitByBothRoutesFirst() {
        List<Map<String, Object>> fused = RagFusion.fuse(List.of(
                new RagFusion.Route("primary", 1.0, List.of(hit("A", false), hit("B", false))),
                new RagFusion.Route("改写词", 0.6, List.of(hit("B", false), hit("C", false)))), 4);

        // B：主路第 2 + 改写词第 1；A：主路第 1；C：改写词第 2
        assertEquals(List.of("B", "A", "C"), titles(fused));
        assertEquals(List.of("primary", "改写词"), fused.get(0).get("routes"));
        assertTrue((Double) fused.get(0).get("fusedScore") > (Double) fused.get(1).get("fusedScore"));
        // 融合只重排与去重，正文与溯源键沿用召回时的原值
        assertEquals("B 正文", fused.get(0).get("content"));
        assertEquals("B", fused.get(0).get("chunkKey"));
    }

    @Test
    @DisplayName("改写词权重低于主路：只有改写词排第一的条目压不过主路排第一的条目")
    void primaryRouteOutweighsExpansion() {
        List<Map<String, Object>> fused = RagFusion.fuse(List.of(
                new RagFusion.Route("primary", 1.0, List.of(hit("A", false))),
                new RagFusion.Route("改写词", 0.6, List.of(hit("B", false)))), 4);

        assertEquals(List.of("A", "B"), titles(fused));
    }

    @Test
    @DisplayName("精确命中以任一路为准：改写词命中精确条目时不应降级为 related")
    void propagatesExactFromAnyRoute() {
        List<Map<String, Object>> fused = RagFusion.fuse(List.of(
                new RagFusion.Route("primary", 1.0, List.of(hit("A", false))),
                new RagFusion.Route("改写词", 0.6, List.of(hit("A", true)))), 4);

        assertEquals(1, fused.size(), "同一条目只能出现一次");
        assertEquals(Boolean.TRUE, fused.get(0).get("exact"));
    }

    @Test
    @DisplayName("单路原样返回（不拷贝、不加字段），保证未开启多路时行为零变化")
    void singleRouteIsReturnedAsIs() {
        List<Map<String, Object>> only = List.of(hit("A", false));

        List<Map<String, Object>> fused = RagFusion.fuse(
                List.of(new RagFusion.Route("primary", 1.0, only)), 4);

        assertSame(only, fused);
    }

    @Test
    @DisplayName("按 topN 截断，空路与空入参不炸")
    void truncatesAndToleratesEmptyInput() {
        List<Map<String, Object>> fused = RagFusion.fuse(List.of(
                new RagFusion.Route("primary", 1.0, List.of(hit("A", false), hit("B", false), hit("C", false))),
                new RagFusion.Route("空路", 0.6, null)), 2);

        assertEquals(List.of("A", "B"), titles(fused));
        assertTrue(RagFusion.fuse(List.of(), 2).isEmpty());
        assertTrue(RagFusion.fuse(null, 2).isEmpty());
    }

    @Test
    @DisplayName("bm25 通道与主路融合：同一条目去重，两路名次合并")
    void fusesBm25RouteAndDeduplicates() {
        List<Map<String, Object>> fused = RagFusion.fuse(List.of(
                new RagFusion.Route(RagFusion.ROUTE_PRIMARY, 1.0,
                        List.of(hit("A", false), hit("B", false))),
                new RagFusion.Route(RagFusion.ROUTE_BM25, 0.4,
                        List.of(hit("A", false), hit("C", false)))), 4);

        assertEquals(List.of("A", "B", "C"), titles(fused));
        assertEquals(1, fused.stream().filter(item -> "A".equals(item.get("title"))).count(),
                "同一条目只能出现一次");
        assertEquals(List.of(RagFusion.ROUTE_PRIMARY, RagFusion.ROUTE_BM25),
                fused.get(0).get("routes"));
    }

    @Test
    @DisplayName("bm25 噪声不挤掉主路第一：主路 top1 即使只在 bm25 排第二仍居首")
    void bm25NoiseDoesNotDisplacePrimaryTop1() {
        List<Map<String, Object>> fused = RagFusion.fuse(List.of(
                new RagFusion.Route(RagFusion.ROUTE_PRIMARY, 1.0, List.of(hit("A", false))),
                new RagFusion.Route(RagFusion.ROUTE_BM25, 0.4,
                        List.of(hit("B", false), hit("A", false)))), 4);

        assertEquals("A", titles(fused).get(0), "主路权重更高，噪声通道不能把主路第一挤下去");
    }
}
