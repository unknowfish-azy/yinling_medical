package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.example.ylysh.entity.KnowledgeGap;
import com.example.ylysh.mapper.KnowledgeGapMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 知识库缺口治理：把「检索没命中」的问题沉淀成可排序的待补清单。
 * <p>
 * 设计取舍：
 * <ul>
 *   <li>写失败绝不影响作答——知识库只是增强，不能被日志拖挂主流程；</li>
 *   <li>同一问法 10 分钟内只落一条，避免用户连问把缺口表刷爆；</li>
 *   <li>按归一化问法聚合，运营看到的是「这一类别问了 37 次」而不是 37 行噪音。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeGapService {

    /** 同一归一化问法的重复记录间隔（毫秒） */
    private static final long DEDUP_MILLIS = 10 * 60 * 1000L;
    /** 查询字段上限，避免异常长文本入库 */
    private static final int MAX_QUERY_LENGTH = 500;

    private final KnowledgeGapMapper gapMapper;

    private final Map<String, Long> lastLogged = new ConcurrentHashMap<>();

    /**
     * 记录一次未命中。
     *
     * @param query     原始检索词
     * @param normalized 归一化检索词
     * @param scene     来源场景
     * @param bestScore 本次最高分（0 表示完全没命中）
     * @param hits      命中条数
     */
    public void record(String query, String normalized, String scene, Long elderId, Long userId,
                       double bestScore, int hits) {
        if (normalized == null || normalized.isBlank()) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastLogged.get(normalized);
        if (last != null && now - last < DEDUP_MILLIS) {
            return;
        }
        lastLogged.put(normalized, now);
        if (lastLogged.size() > 512) {
            // 简单的自我瘦身：超过阈值清掉过期键，避免长跑内存膨胀
            lastLogged.entrySet().removeIf(entry -> now - entry.getValue() >= DEDUP_MILLIS);
        }
        try {
            KnowledgeGap gap = new KnowledgeGap();
            gap.setQuery(truncate(query, MAX_QUERY_LENGTH));
            gap.setNormalized(truncate(normalized, 200));
            gap.setScene(scene);
            gap.setElderId(elderId);
            gap.setUserId(userId);
            gap.setBestScore(BigDecimal.valueOf(Math.round(bestScore * 100) / 100.0));
            gap.setHits(hits);
            gap.setCreatedAt(LocalDateTime.now());
            gapMapper.insert(gap);
        } catch (Exception e) {
            log.debug("知识缺口记录失败（不影响作答）：{}", e.getMessage());
        }
    }

    /**
     * 按归一化问法聚合的高频缺口，供运营排优先级。
     *
     * @param days  回看天数
     * @param limit 返回条数
     */
    public List<Map<String, Object>> top(int days, int limit) {
        int window = Math.max(days, 1);
        int size = Math.min(Math.max(limit, 1), 100);
        QueryWrapper<KnowledgeGap> wrapper = new QueryWrapper<>();
        wrapper.select("normalized",
                        "MIN(query) AS sample_query",
                        "COUNT(*) AS hits",
                        "MAX(best_score) AS best_score",
                        "MAX(created_at) AS last_at")
                .ge("created_at", LocalDateTime.now().minusDays(window))
                .isNotNull("normalized")
                .groupBy("normalized")
                .orderByDesc("hits")
                .last("LIMIT " + size);
        List<Map<String, Object>> rows;
        try {
            rows = gapMapper.selectMaps(wrapper);
        } catch (Exception e) {
            log.warn("知识缺口聚合查询失败：{}", e.getMessage());
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("normalized", row.get("normalized"));
            item.put("sampleQuery", row.get("sample_query"));
            item.put("hits", toInt(row.get("hits")));
            item.put("bestScore", toDouble(row.get("best_score")));
            item.put("lastAt", row.get("last_at") == null ? null : String.valueOf(row.get("last_at")));
            result.add(item);
        }
        return result;
    }

    /** 缺口总量，用于判断"知识库还差多少" */
    public long count(int days) {
        try {
            return gapMapper.selectCount(new QueryWrapper<KnowledgeGap>()
                    .ge("created_at", LocalDateTime.now().minusDays(Math.max(days, 1))));
        } catch (Exception e) {
            return 0;
        }
    }

    private int toInt(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private double toDouble(Object value) {
        if (value instanceof Number number) {
            return Math.round(number.doubleValue() * 10) / 10.0;
        }
        return 0;
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
