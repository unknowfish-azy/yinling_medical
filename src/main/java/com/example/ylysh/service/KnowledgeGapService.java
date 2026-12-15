package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 知识库缺口治理：把「检索没命中」的问题沉淀成可排序、可闭环的待补清单。
 * <p>
 * 设计取舍：
 * <ul>
 *   <li>写失败绝不影响作答——知识库只是增强，不能被日志拖挂主流程；</li>
 *   <li>同一问法 10 分钟内只落一条，避免用户连问把缺口表刷爆；</li>
 *   <li>按归一化问法聚合，运营看到的是「这一类别问了 37 次」而不是 37 行噪音；</li>
 *   <li>缺口有状态机（OPEN → IN_PROGRESS → RESOLVED/IGNORED），补录知识后可追溯闭环。</li>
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

    /** 待处理：新缺口落库默认状态 */
    public static final String STATUS_OPEN = "OPEN";
    /** 处理中：已认领但未完成 */
    public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    /** 已解决：知识已补录并复核 */
    public static final String STATUS_RESOLVED = "RESOLVED";
    /** 已忽略：判定无需补录 */
    public static final String STATUS_IGNORED = "IGNORED";

    private static final Set<String> STATUSES =
            Set.of(STATUS_OPEN, STATUS_IN_PROGRESS, STATUS_RESOLVED, STATUS_IGNORED);

    /** 类目：知识库完全没命中 */
    public static final String CATEGORY_MISSING = "未收录";
    /** 类目：命中了但没给出可用的推荐量 */
    public static final String CATEGORY_WEAK_HIT = "未给推荐量";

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
            gap.setStatus(STATUS_OPEN);
            gap.setCategory(inferCategory(bestScore, hits));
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

    /**
     * 缺口中心列表：按状态/类目筛选的明细，按时间倒序。
     *
     * @param days     回看天数
     * @param status   状态过滤，空表示不过滤
     * @param category 类目过滤，空表示不过滤
     * @param limit    返回条数，上限 200
     */
    public List<KnowledgeGap> list(int days, String status, String category, int limit) {
        int size = Math.min(Math.max(limit, 1), 200);
        QueryWrapper<KnowledgeGap> wrapper = new QueryWrapper<>();
        wrapper.ge("created_at", LocalDateTime.now().minusDays(Math.max(days, 1)));
        if (status != null && !status.isBlank()) {
            wrapper.eq("status", status);
        }
        if (category != null && !category.isBlank()) {
            wrapper.eq("category", category);
        }
        wrapper.orderByDesc("created_at").last("LIMIT " + size);
        try {
            return gapMapper.selectList(wrapper);
        } catch (Exception e) {
            log.warn("知识缺口明细查询失败：{}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 缺口中心统计：总量、按状态分布、按类目分布、待处理数。
     */
    public Map<String, Object> stats(int days) {
        int window = Math.max(days, 1);
        LocalDateTime since = LocalDateTime.now().minusDays(window);
        Map<String, Object> byStatus = new LinkedHashMap<>();
        Map<String, Object> byCategory = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> rows = gapMapper.selectMaps(new QueryWrapper<KnowledgeGap>()
                    .select("status", "COUNT(*) AS cnt")
                    .ge("created_at", since)
                    .groupBy("status"));
            for (Map<String, Object> row : rows) {
                byStatus.put(String.valueOf(row.get("status")), toInt(row.get("cnt")));
            }
            rows = gapMapper.selectMaps(new QueryWrapper<KnowledgeGap>()
                    .select("category", "COUNT(*) AS cnt")
                    .ge("created_at", since)
                    .isNotNull("category")
                    .groupBy("category")
                    .orderByDesc("cnt"));
            for (Map<String, Object> row : rows) {
                byCategory.put(String.valueOf(row.get("category")), toInt(row.get("cnt")));
            }
        } catch (Exception e) {
            log.warn("知识缺口统计失败：{}", e.getMessage());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", window);
        data.put("total", count(window));
        data.put("byStatus", byStatus);
        data.put("byCategory", byCategory);
        data.put("openCount", byStatus.getOrDefault(STATUS_OPEN, 0));
        return data;
    }

    /**
     * 单条缺口状态流转。
     *
     * @param id        缺口 id
     * @param status    目标状态，必须属于 {@link #STATUSES}
     * @param operatorId 操作人账号
     * @param note      处理说明
     */
    public void updateStatus(Long id, String status, Long operatorId, String note) {
        requireStatus(status);
        if (gapMapper.selectById(id) == null) {
            throw new IllegalArgumentException("缺口不存在：" + id);
        }
        gapMapper.update(null, statusWrapper("id", id, status, operatorId, note));
    }

    /**
     * 按归一化问法批量流转状态：聚合视图里的一类缺口对应多行，需要一次性闭环。
     *
     * @return 实际更新的行数
     */
    public int batchStatus(String normalized, String status, Long operatorId, String note) {
        requireStatus(status);
        if (normalized == null || normalized.isBlank()) {
            return 0;
        }
        return gapMapper.update(null,
                statusWrapper("normalized", normalized, status, operatorId, note));
    }

    private UpdateWrapper<KnowledgeGap> statusWrapper(String column, Object value, String status,
                                                      Long operatorId, String note) {
        UpdateWrapper<KnowledgeGap> wrapper = new UpdateWrapper<>();
        wrapper.eq(column, value).set("status", status);
        if (STATUS_RESOLVED.equals(status) || STATUS_IGNORED.equals(status)) {
            wrapper.set("resolved_at", LocalDateTime.now())
                    .set("resolved_by", operatorId)
                    .set("resolution_note", truncate(note, 500));
        } else {
            // 重新打开或认领时清空上一轮解决信息，避免状态与解决记录不一致
            wrapper.set("resolved_at", null)
                    .set("resolved_by", null)
                    .set("resolution_note", null);
        }
        return wrapper;
    }

    private void requireStatus(String status) {
        if (!STATUSES.contains(status)) {
            throw new IllegalArgumentException("非法的缺口状态：" + status);
        }
    }

    /** 命中为 0 视为知识未收录；有命中但低分视为未给推荐量 */
    private String inferCategory(double bestScore, int hits) {
        return hits <= 0 ? CATEGORY_MISSING : CATEGORY_WEAK_HIT;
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
