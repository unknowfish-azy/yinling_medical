package com.example.ylysh.ml.reminder;

/**
 * 提醒响应历史统计（由现有 {@code elder_reminder} 表聚合，不新建表）。
 * <p>
 * 供规则基线与后续特征工程共用。所有统计只使用给定时间点之前的数据，
 * 避免时间泄漏。
 *
 * @param windowDays        统计窗口（天）
 * @param total             窗口内提醒总数
 * @param responded         已确认数（status=1）
 * @param missed            已过期数（status=2），规则基线语义下的"未响应"
 * @param pending           待确认数（status=0），不计入响应/未响应
 * @param responseRate      响应率 = responded / (responded + missed)
 * @param delayMean        已确认提醒的响应延迟均值（分钟）
 * @param delayMedian      已确认提醒的响应延迟中位数（分钟）
 * @param delayStd         已确认提醒的响应延迟标准差（分钟）
 * @param consecutiveMissed 最近连续未响应次数
 * @param enoughHistory     窗口内有效样本是否达到 {@value ReminderContext#MIN_HISTORY_DAYS} 天
 */
public record ReminderHistoryStats(
        int windowDays,
        int total,
        int responded,
        int missed,
        int pending,
        double responseRate,
        double delayMean,
        double delayMedian,
        double delayStd,
        int consecutiveMissed,
        boolean enoughHistory) {

    public ReminderHistoryStats {
        if (windowDays <= 0) {
            throw new IllegalArgumentException("windowDays 必须为正：" + windowDays);
        }
        if (total < 0 || responded < 0 || missed < 0 || pending < 0) {
            throw new IllegalArgumentException("统计计数不能为负");
        }
        if (responseRate < 0 || responseRate > 1) {
            throw new IllegalArgumentException("responseRate 必须在 0-1 之间：" + responseRate);
        }
        if (delayMean < 0 || delayMedian < 0 || delayStd < 0) {
            throw new IllegalArgumentException("响应延迟统计不能为负");
        }
    }

    /** 空统计，用于无数据场景，避免 null 与误判 */
    public static ReminderHistoryStats empty(int windowDays) {
        return new ReminderHistoryStats(windowDays, 0, 0, 0, 0, 0, 0, 0, 0, 0, false);
    }
}
