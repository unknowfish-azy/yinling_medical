package com.example.ylysh.service;

import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.entity.MedicationPlan;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 应服剂次的唯一取数规则：<b>台账优先，台账没有的日期回退到计划推算</b>。
 * <p>
 * 为什么不直接全用台账：
 * <ul>
 *   <li>台账是后加的，历史窗口里没有物化记录，全用台账会把过去算成「应服 0 剂」，
 *       依从率反而失真；</li>
 *   <li>台账物化是定时任务，服务停机几天就会出现空洞，回退推算能兜住；</li>
 *   <li>同一天只要台账有记录就以台账为准——这正是它的价值：老人改了服药时间、
 *       停了一种药，分母按当时真实应服算，而不是被今天的计划改写。</li>
 * </ul>
 * 纯函数，不依赖数据库，便于单测覆盖边界（空台账、半天台账、全取消）。
 */
public final class DoseLedger {

    private DoseLedger() {
    }

    /**
     * 一次区间统计的口径快照。
     *
     * @param count      最终应服剂次
     * @param fromLedger 其中由台账贡献的剂次
     * @param fromPlan   其中由计划推算回退贡献的剂次
     */
    public record Due(int count, int fromLedger, int fromPlan) {

        /** 口径来源：ledger / plan_estimate / mixed */
        public String source() {
            if (fromLedger > 0 && fromPlan > 0) {
                return "mixed";
            }
            return fromLedger > 0 ? "ledger" : "plan_estimate";
        }

        public boolean hasLedger() {
            return fromLedger > 0;
        }
    }

    /**
     * 区间应服剂次，左闭右开。
     *
     * @param plans 该老人启用中的用药计划（回退推算用）
     * @param tasks 同区间内该老人的台账（可为空）
     */
    public static Due dueBetween(List<MedicationPlan> plans, List<DoseTask> tasks,
                                 LocalDate startInclusive, LocalDate endExclusive) {
        if (startInclusive == null || endExclusive == null || !startInclusive.isBefore(endExclusive)) {
            return new Due(0, 0, 0);
        }
        Map<LocalDate, Integer> ledgerByDay = countByDay(tasks);
        List<MedicationPlan> safePlans = plans == null ? List.of() : plans;

        int total = 0;
        int fromLedger = 0;
        int fromPlan = 0;
        for (LocalDate day = startInclusive; day.isBefore(endExclusive); day = day.plusDays(1)) {
            int ledgerDoses = ledgerByDay.getOrDefault(day, 0);
            if (ledgerDoses > 0) {
                total += ledgerDoses;
                fromLedger += ledgerDoses;
            } else {
                int planDoses = DoseSchedule.dueOn(safePlans, day);
                total += planDoses;
                fromPlan += planDoses;
            }
        }
        return new Due(total, fromLedger, fromPlan);
    }

    /** 截至今天的近 {@code days} 天（含今天已到点的剂次） */
    public static Due dueLastDays(List<MedicationPlan> plans, List<DoseTask> tasks, int days) {
        int window = Math.max(days, 1);
        LocalDate today = LocalDate.now();
        return dueBetween(plans, tasks, today.minusDays(window - 1L), today.plusDays(1));
    }

    /** 单日应服剂次 */
    public static Due dueOn(List<MedicationPlan> plans, List<DoseTask> tasks, LocalDate day) {
        return dueBetween(plans, tasks, day, day == null ? null : day.plusDays(1));
    }

    /**
     * 按日汇总台账剂次，跳过「已取消」——取消的剂次本就不该发生，不能算应服。
     */
    private static Map<LocalDate, Integer> countByDay(List<DoseTask> tasks) {
        Map<LocalDate, Integer> byDay = new HashMap<>();
        if (tasks == null) {
            return byDay;
        }
        for (DoseTask task : tasks) {
            if (task == null || task.getDueDate() == null || !task.countsAsDue()) {
                continue;
            }
            byDay.merge(task.getDueDate(), 1, Integer::sum);
        }
        return byDay;
    }
}
