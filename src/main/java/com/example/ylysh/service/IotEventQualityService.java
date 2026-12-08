package com.example.ylysh.service;

import com.example.ylysh.entity.IotEvent;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 设备事件数据质量检测服务。
 * <p>
 * 只做判定，不改表、不触发告警：把「乱序 / 缺失 / 重复」识别出来，交由调用方决定
 * 补拉、告警或过滤统计。核心方法 {@link #assess} 是纯函数，不依赖 Spring 容器与数据库。
 * <p>
 * 设计原则（对齐路线图 4.6 与 fail-closed）：
 * <ul>
 *   <li>不把设备离线、单次异常或数据缺失直接判定为健康异常；缺失只建议补拉或告警；</li>
 *   <li>处于容差内的抖动不记乱序，避免误报；</li>
 *   <li>时间戳缺失的事件跳过时间类判定，不因此判异常。</li>
 * </ul>
 */
@Service
public class IotEventQualityService {

    /** 质量问题类型。 */
    public enum Issue {
        /** 重复上报（已归并到主事件或同指纹短窗重复） */
        DUPLICATE,
        /** 时间戳乱序（晚到事件早于先到事件超过容差） */
        OUT_OF_ORDER,
        /** 数据缺失（间隔过大或长时间无上报） */
        MISSING
    }

    /** 建议动作。 */
    public static final String ACTION_REPULL = "REQUEST_REPULL";
    public static final String ACTION_ALERT = "ALERT";
    public static final String ACTION_DEDUPE = "IGNORE_DUPLICATE";

    /** 单条质量问题。 */
    public record Finding(Issue issue, String detail) {
    }

    /** 检测规则。所有时长必须非负。 */
    public record Rules(Duration expectedInterval, Duration orderTolerance,
                        Duration duplicateWindow, Duration maxStale) {

        public Rules {
            if (expectedInterval == null || expectedInterval.isNegative() || expectedInterval.isZero()) {
                throw new IllegalArgumentException("expectedInterval 必须为正时长");
            }
            if (orderTolerance == null || orderTolerance.isNegative()) {
                throw new IllegalArgumentException("orderTolerance 不能为负");
            }
            if (duplicateWindow == null || duplicateWindow.isNegative()) {
                throw new IllegalArgumentException("duplicateWindow 不能为负");
            }
            if (maxStale == null || maxStale.isNegative()) {
                throw new IllegalArgumentException("maxStale 不能为负");
            }
        }

        /** 默认规则：期望 5 分钟一报，乱序容差 30 秒，重复窗 60 秒，陈旧阈值 30 分钟。 */
        public static Rules defaults() {
            return new Rules(Duration.ofMinutes(5), Duration.ofSeconds(30),
                    Duration.ofSeconds(60), Duration.ofMinutes(30));
        }
    }

    /** 质量检测报告。 */
    public record QualityReport(String deviceSn, int events, boolean healthy,
                                int duplicateCount, int outOfOrderCount, int missingCount,
                                List<Finding> findings, List<String> recommendedActions) {

        /** 无质量问题的空报告。 */
        static QualityReport healthy(String deviceSn, int events) {
            return new QualityReport(deviceSn, events, true, 0, 0, 0,
                    List.of(), List.of());
        }
    }

    /**
     * 评估一个设备的事件序列。
     *
     * @param deviceSn 设备序列号，可为空
     * @param events   事件列表，按到达顺序传入；可为 null / 空
     * @param rules    检测规则，为 null 时使用默认规则
     * @return 质量检测报告；null / 空列表返回健康报告
     */
    public QualityReport assess(String deviceSn, List<IotEvent> events, Rules rules) {
        Rules effective = rules == null ? Rules.defaults() : rules;
        if (events == null || events.isEmpty()) {
            return QualityReport.healthy(deviceSn, 0);
        }

        List<Finding> findings = new ArrayList<>();
        List<String> actions = new ArrayList<>();
        int duplicateCount = 0;
        int outOfOrderCount = 0;
        int missingCount = 0;

        // 1) 重复：已归并（canonicalId 非空）或同指纹落在重复窗内
        Set<String> seenFingerprint = new HashSet<>();
        LocalDateTime windowStart = null;
        for (IotEvent event : events) {
            if (event == null) {
                continue;
            }
            boolean duplicate = event.getCanonicalId() != null && event.getCanonicalId() > 0;
            String fingerprint = event.getFingerprint();
            if (!duplicate && fingerprint != null && !fingerprint.isBlank()) {
                LocalDateTime time = event.getCreateTime();
                if (windowStart == null && time != null) {
                    windowStart = time;
                }
                boolean inWindow = windowStart == null || time == null
                        || Duration.between(windowStart, time).abs().compareTo(effective.duplicateWindow()) <= 0;
                if (inWindow && !seenFingerprint.add(fingerprint)) {
                    duplicate = true;
                }
            }
            if (duplicate) {
                duplicateCount++;
                findings.add(new Finding(Issue.DUPLICATE,
                        "device=" + deviceSn + " fingerprint=" + fingerprint + " canonicalId=" + event.getCanonicalId()));
            }
        }
        if (duplicateCount > 0) {
            actions.add(ACTION_DEDUPE);
        }

        // 2) 乱序：按到达顺序，时间戳回退超过容差
        LocalDateTime previous = null;
        for (IotEvent event : events) {
            if (event == null || event.getCreateTime() == null) {
                continue;
            }
            LocalDateTime current = event.getCreateTime();
            if (previous != null && current.isBefore(previous.minus(effective.orderTolerance()))) {
                outOfOrderCount++;
                findings.add(new Finding(Issue.OUT_OF_ORDER,
                        "device=" + deviceSn + " 回退 " + Duration.between(current, previous).toMillis() + "ms"));
            }
            previous = current;
        }

        // 3) 缺失：时间排序后相邻间隔过大，估算缺失条数
        List<LocalDateTime> times = events.stream()
                .filter(item -> item != null && item.getCreateTime() != null)
                .map(IotEvent::getCreateTime)
                .sorted()
                .toList();
        Duration gapThreshold = effective.expectedInterval().plus(effective.orderTolerance());
        for (int i = 1; i < times.size(); i++) {
            Duration gap = Duration.between(times.get(i - 1), times.get(i));
            if (gap.compareTo(gapThreshold) > 0) {
                long missed = gap.dividedBy(effective.expectedInterval()) - 1;
                missed = Math.max(missed, 1);
                missingCount += (int) missed;
                findings.add(new Finding(Issue.MISSING,
                        "device=" + deviceSn + " 间隔 " + gap.toMillis() + "ms，估算缺失 " + missed + " 条"));
            }
        }
        if (missingCount > 0) {
            actions.add(ACTION_REPULL);
        }

        // 4) 陈旧：最后一条事件超过 maxStale 未上报
        LocalDateTime now = LocalDateTime.now();
        if (!times.isEmpty()) {
            LocalDateTime latest = times.get(times.size() - 1);
            Duration stale = Duration.between(latest, now);
            if (stale.compareTo(effective.maxStale()) > 0) {
                missingCount++;
                findings.add(new Finding(Issue.MISSING,
                        "device=" + deviceSn + " 已 " + stale.toMinutes() + " 分钟无上报，建议告警"));
                if (!actions.contains(ACTION_ALERT)) {
                    actions.add(ACTION_ALERT);
                }
            }
        }

        boolean healthy = findings.isEmpty();
        if (healthy) {
            return new QualityReport(deviceSn, events.size(), true, 0, 0, 0, List.of(), List.of());
        }
        return new QualityReport(deviceSn, events.size(), false,
                duplicateCount, outOfOrderCount, missingCount, List.copyOf(findings), List.copyOf(actions));
    }

    /** 便捷重载：使用默认规则。 */
    public QualityReport assess(String deviceSn, List<IotEvent> events) {
        return assess(deviceSn, events, Rules.defaults());
    }

    /** 按时间排序的副本（供调用方过滤统计使用）。 */
    public List<IotEvent> sortedByTime(List<IotEvent> events) {
        if (events == null) {
            return List.of();
        }
        return events.stream()
                .filter(event -> event != null && event.getCreateTime() != null)
                .sorted(Comparator.comparing(IotEvent::getCreateTime))
                .toList();
    }
}
