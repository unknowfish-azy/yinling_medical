package com.example.ylysh.ml.reminder;

import com.example.ylysh.entity.ElderReminder;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 从 {@code elder_reminder} 历史记录聚合提醒响应统计。
 * <p>
 * 这是规则基线接入现有系统的适配层：不新建表、不改动实体，只读聚合。
 * 语义与规则基线严格一致——只有"已过期"计为未响应，"待确认"不参与判定，
 * 避免把未知当成已响应或未响应。
 */
public final class ReminderHistoryCalculator {

    private ReminderHistoryCalculator() {
    }

    /**
     * 计算指定老人在 {@code now} 之前 {@code windowDays} 天内的提醒响应统计。
     *
     * @param reminders  历史提醒（可乱序、可包含其他老人）
     * @param elderId    目标老人
     * @param now        统计截止时间点（只使用该时间点之前的数据）
     * @param windowDays 统计窗口天数
     */
    public static ReminderHistoryStats compute(List<ElderReminder> reminders, Long elderId,
                                               LocalDateTime now, int windowDays) {
        if (elderId == null) {
            throw new IllegalArgumentException("elderId 不能为空");
        }
        if (now == null) {
            throw new IllegalArgumentException("now 不能为空");
        }
        if (windowDays <= 0) {
            throw new IllegalArgumentException("windowDays 必须为正：" + windowDays);
        }
        LocalDateTime start = now.minusDays(windowDays);

        List<ElderReminder> scoped = new ArrayList<>();
        for (ElderReminder reminder : reminders == null ? List.<ElderReminder>of() : reminders) {
            if (reminder == null || !elderId.equals(reminder.getElderId())) {
                continue;
            }
            LocalDateTime createdAt = reminder.getCreatedAt();
            if (createdAt == null || createdAt.isBefore(start) || createdAt.isAfter(now)) {
                continue;
            }
            scoped.add(reminder);
        }
        scoped.sort(Comparator.comparing(ElderReminder::getCreatedAt));

        int responded = 0;
        int missed = 0;
        int pending = 0;
        List<Double> delays = new ArrayList<>();
        for (ElderReminder reminder : scoped) {
            Integer status = reminder.getStatus();
            if (status == null) {
                continue;
            }
            switch (status) {
                case ElderReminder.STATUS_ACKED -> {
                    responded++;
                    delays.add(delayMinutes(reminder));
                }
                case ElderReminder.STATUS_EXPIRED -> missed++;
                case ElderReminder.STATUS_PENDING -> pending++;
                default -> {
                    // 未知状态不计入，避免污染统计
                }
            }
        }

        int valid = responded + missed;
        double responseRate = valid == 0 ? 0 : (double) responded / valid;
        double[] delayStats = meanMedianStd(delays);
        int consecutiveMissed = countConsecutiveMissed(scoped);

        return new ReminderHistoryStats(
                windowDays, scoped.size(), responded, missed, pending,
                responseRate, delayStats[0], delayStats[1], delayStats[2],
                consecutiveMissed, windowDays >= ReminderContext.MIN_HISTORY_DAYS && valid > 0);
    }

    /** 响应延迟（分钟）；时间缺失或异常时按 0 处理，保证不抛异常 */
    private static double delayMinutes(ElderReminder reminder) {
        LocalDateTime createdAt = reminder.getCreatedAt();
        LocalDateTime ackAt = reminder.getAckAt();
        if (createdAt == null || ackAt == null) {
            return 0;
        }
        long minutes = Duration.between(createdAt, ackAt).toMinutes();
        return Math.max(0, minutes);
    }

    /** 返回 {均值, 中位数, 标准差}；无数据时全为 0 */
    private static double[] meanMedianStd(List<Double> values) {
        if (values.isEmpty()) {
            return new double[]{0, 0, 0};
        }
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        double sum = 0;
        for (double value : sorted) {
            sum += value;
        }
        double mean = sum / sorted.size();
        double median = sorted.size() % 2 == 1
                ? sorted.get(sorted.size() / 2)
                : (sorted.get(sorted.size() / 2 - 1) + sorted.get(sorted.size() / 2)) / 2;
        double variance = 0;
        if (sorted.size() > 1) {
            for (double value : sorted) {
                variance += (value - mean) * (value - mean);
            }
            variance /= (sorted.size() - 1);
        }
        return new double[]{mean, median, Math.sqrt(variance)};
    }

    /** 从最近一条往前数连续"已过期"次数 */
    private static int countConsecutiveMissed(List<ElderReminder> sorted) {
        int count = 0;
        for (int i = sorted.size() - 1; i >= 0; i--) {
            Integer status = sorted.get(i).getStatus();
            if (status != null && status == ElderReminder.STATUS_EXPIRED) {
                count++;
            } else {
                break;
            }
        }
        return count;
    }
}
