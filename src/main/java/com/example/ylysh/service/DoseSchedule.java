package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * 应服剂次（due）计算：把「用药计划」折算成某一天/某个区间内"本应服用多少次"。
 * <p>
 * 依从率的分母必须是「应服剂次」而不是「记录条数」——记录条数是提醒触发的产物，
 * 老人没收到提醒、系统识别失败、计划中途新增，都会让记录条数偏离真实应服次数。
 * <p>
 * 计算口径：
 * <ul>
 *   <li>计划在该日之前创建，才计为当日应服（避免新增计划被追溯进历史分母）；</li>
 *   <li>查询当天时只统计「提醒时间已过」的剂次，否则早上 8 点就会把晚上的药算成漏服；</li>
 *   <li>停用/已完成计划不计入（调用方只传启用中的计划）。</li>
 * </ul>
 */
public final class DoseSchedule {

    private DoseSchedule() {
    }

    /**
     * 单个自然日的应服剂次。
     *
     * @param plans 启用中的用药计划
     * @param day   目标日期
     */
    public static int dueOn(List<MedicationPlan> plans, LocalDate day) {
        if (plans == null || plans.isEmpty() || day == null) {
            return 0;
        }
        boolean today = day.equals(LocalDate.now());
        LocalTime limit = today ? LocalTime.now() : LocalTime.MAX;
        int count = 0;
        for (MedicationPlan plan : plans) {
            if (plan.getCreatedAt() != null && !plan.getCreatedAt().isBefore(day.plusDays(1).atStartOfDay())) {
                continue;
            }
            if (today && (plan.getRemindTime() == null || plan.getRemindTime().isAfter(limit))) {
                continue;
            }
            count++;
        }
        return count;
    }

    /**
     * 区间应服剂次，左闭右开。
     *
     * @param plans           启用中的用药计划
     * @param startInclusive  起始日期（含）
     * @param endExclusive    结束日期（不含），通常为「明天」
     */
    public static int dueBetween(List<MedicationPlan> plans, LocalDate startInclusive, LocalDate endExclusive) {
        if (plans == null || plans.isEmpty() || startInclusive == null || endExclusive == null) {
            return 0;
        }
        int total = 0;
        for (LocalDate day = startInclusive; day.isBefore(endExclusive); day = day.plusDays(1)) {
            total += dueOn(plans, day);
        }
        return total;
    }

    /**
     * 截至今天的近 {@code days} 天应服剂次（含今天已到点的剂次）。
     */
    public static int dueLastDays(List<MedicationPlan> plans, int days) {
        int window = Math.max(days, 1);
        LocalDate today = LocalDate.now();
        return dueBetween(plans, today.minusDays(window - 1L), today.plusDays(1));
    }
}
