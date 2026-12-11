package com.example.ylysh.service.rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多路召回融合：Reciprocal Rank Fusion（RRF）。
 * <p>
 * Multi-Query 的每条改写词、HyDE 的假设答案各算一路召回，但不同路的原始分数不可比
 * （关键词是整数加权、向量是余弦、图谱是路径分），直接相加会让某一路的量纲吃掉其他路。
 * RRF 只看名次：每条在第 {@code rank} 位得 {@code weight / (K + rank + 1)}，多路命中自然累加，
 * 「两路都排前面」比「一路排第一」更可信。
 * <p>
 * 融合只重排与去重，不改写命中内容：正文、来源、chunkKey 全部沿用召回时的原值，
 * 保证溯源与复核口径不受影响。
 */
public final class RagFusion {

    /** RRF 平滑常数：越小越强调靠前名次，60 是原论文给出的经验值 */
    public static final int RRF_K = 60;

    /** 通道来源标签：主路（向量/关键词合并）、纯向量、词表加权关键词、HyDE 假设答案 */
    public static final String ROUTE_PRIMARY = "primary";
    public static final String ROUTE_VECTOR = "vector";
    public static final String ROUTE_BM25 = "bm25";
    public static final String ROUTE_HYDE = "hyde";

    private RagFusion() {
    }

    /**
     * 融合多路召回结果。
     *
     * @param routes 各路结果，{@code hits} 的顺序即该路的名次
     * @param topN   融合后保留条数
     * @return 按融合分降序的命中列表；只有一路时原样返回，不做任何拷贝
     */
    public static List<Map<String, Object>> fuse(List<Route> routes, int topN) {
        if (routes == null || routes.isEmpty()) {
            return List.of();
        }
        if (routes.size() == 1) {
            List<Map<String, Object>> only = routes.get(0).hits();
            return only == null ? List.of() : only;
        }
        Map<String, Map<String, Object>> byTitle = new LinkedHashMap<>();
        Map<String, Double> scores = new HashMap<>();
        Map<String, List<String>> routeNames = new HashMap<>();
        for (Route route : routes) {
            if (route == null || route.hits() == null) {
                continue;
            }
            int rank = 0;
            for (Map<String, Object> hit : route.hits()) {
                if (hit == null) {
                    continue;
                }
                String title = title(hit);
                if (title.isEmpty()) {
                    continue;
                }
                double contribution = Math.max(route.weight(), 0) / (RRF_K + rank + 1.0);
                Map<String, Object> existing = byTitle.get(title);
                if (existing == null) {
                    Map<String, Object> copy = new LinkedHashMap<>(hit);
                    byTitle.put(title, copy);
                    scores.put(title, contribution);
                    List<String> names = new ArrayList<>();
                    names.add(route.name());
                    routeNames.put(title, names);
                } else {
                    scores.merge(title, contribution, Double::sum);
                    routeNames.get(title).add(route.name());
                    // 精确命中以任一路为准：改写词命中了原话没命中的条目时，tier 不应降级
                    if (Boolean.TRUE.equals(hit.get("exact"))) {
                        existing.put("exact", Boolean.TRUE);
                    }
                }
                rank++;
            }
        }
        List<Map<String, Object>> merged = new ArrayList<>(byTitle.values());
        // List.sort 是稳定排序：同分时保持首次出现顺序，避免同分条目来回抖动
        merged.sort(Comparator.comparingDouble(
                (Map<String, Object> hit) -> scores.getOrDefault(title(hit), 0.0)).reversed());
        for (Map<String, Object> hit : merged) {
            String title = title(hit);
            hit.put("fusedScore", Math.round(scores.getOrDefault(title, 0.0) * 10000) / 10000.0);
            hit.put("routes", List.copyOf(routeNames.getOrDefault(title, List.of())));
        }
        int limit = Math.min(Math.max(topN, 1), merged.size());
        return new ArrayList<>(merged.subList(0, limit));
    }

    private static String title(Map<String, Object> hit) {
        Object value = hit.get("title");
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** 一路召回：名称用于观测，权重反映该路的可信度（主路 1.0，改写词与假设答案都应小于 1） */
    public record Route(String name, double weight, List<Map<String, Object>> hits) {

        public Route {
            if (name == null || name.isBlank()) {
                name = ROUTE_PRIMARY;
            }
            if (hits == null) {
                hits = List.of();
            }
        }
    }
}
