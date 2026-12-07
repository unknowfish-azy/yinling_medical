package com.example.ylysh.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * IoT 事件小时聚合：把海量事件按「小时 + 类型 + 老人」滚动汇总，趋势查询不再扫全量流水表。
 * <p>
 * 使用 INSERT ... ON DUPLICATE KEY UPDATE 幂等重算，设备补传或延迟入库后重跑同一小时也不会重复计数。
 */
@Service
@RequiredArgsConstructor
public class IotEventHourlyService {

    private final JdbcTemplate jdbcTemplate;

    /**
     * 重算某个整点小时的聚合结果。
     *
     * @return 写入/更新的聚合行数
     */
    public int rollup(LocalDateTime hour) {
        LocalDateTime start = hour.truncatedTo(ChronoUnit.HOURS);
        String sql = """
                INSERT INTO iot_event_hourly
                    (bucket_hour, event_type, elder_id, total, danger_count, warning_count,
                     blocked_count, duplicate_count)
                SELECT ?, event_type, elder_id,
                       COUNT(*),
                       SUM(CASE WHEN level = 'danger' THEN 1 ELSE 0 END),
                       SUM(CASE WHEN level = 'warning' THEN 1 ELSE 0 END),
                       SUM(CASE WHEN value_text LIKE '%命中屏蔽规则%' THEN 1 ELSE 0 END),
                       SUM(CASE WHEN canonical_id IS NOT NULL THEN 1 ELSE 0 END)
                FROM iot_event
                WHERE create_time >= ? AND create_time < ?
                  -- 排除演示/模拟来源（dedupe_note 以 [demo] 前缀约定标记），避免污染事件指标
                  AND (dedupe_note IS NULL OR dedupe_note NOT LIKE '[demo]%')
                GROUP BY event_type, elder_id
                ON DUPLICATE KEY UPDATE
                    total = VALUES(total),
                    danger_count = VALUES(danger_count),
                    warning_count = VALUES(warning_count),
                    blocked_count = VALUES(blocked_count),
                    duplicate_count = VALUES(duplicate_count)
                """;
        return jdbcTemplate.update(sql, start, start, start.plusHours(1));
    }

    /**
     * 最近 N 小时的聚合结果。
     *
     * @param hours    小时数，1~168
     * @param elderIds 限定老人；null 表示不限制（管理端）
     */
    public List<Map<String, Object>> recent(int hours, List<Long> elderIds) {
        int size = Math.min(168, Math.max(1, hours));
        LocalDateTime since = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS).minusHours(size - 1L);

        StringBuilder sql = new StringBuilder("""
                SELECT bucket_hour AS bucketHour, event_type AS eventType, elder_id AS elderId,
                       total, danger_count AS dangerCount, warning_count AS warningCount,
                       blocked_count AS blockedCount, duplicate_count AS duplicateCount
                FROM iot_event_hourly
                WHERE bucket_hour >= ?
                """);
        List<Object> args = new ArrayList<>();
        args.add(since);
        if (elderIds != null) {
            if (elderIds.isEmpty()) {
                return List.of();
            }
            sql.append(" AND elder_id IN (")
                    .append(String.join(",", java.util.Collections.nCopies(elderIds.size(), "?")))
                    .append(')');
            args.addAll(elderIds);
        }
        sql.append(" ORDER BY bucket_hour DESC, event_type");
        return jdbcTemplate.queryForList(sql.toString(), args.toArray());
    }
}
