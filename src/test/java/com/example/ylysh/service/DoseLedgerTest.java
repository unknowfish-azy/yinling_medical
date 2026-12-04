package com.example.ylysh.service;

import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.entity.MedicationPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 应服剂次口径：台账优先、缺失回退，且历史不会被今天的计划改写。
 */
class DoseLedgerTest {

    private static final LocalDate TODAY = LocalDate.now();
    private static final LocalDate D3 = TODAY.minusDays(3);
    private static final LocalDate D2 = TODAY.minusDays(2);
    private static final LocalDate D1 = TODAY.minusDays(1);

    private MedicationPlan plan(long id, String time) {
        MedicationPlan plan = new MedicationPlan();
        plan.setId(id);
        plan.setElderId(1L);
        plan.setMedicineName("二甲双胍");
        plan.setStatus(MedicationPlan.STATUS_ENABLED);
        plan.setRemindTime(LocalTime.parse(time));
        plan.setCreatedAt(LocalDateTime.now().minusDays(30));
        return plan;
    }

    private DoseTask task(long planId, LocalDate day, String time, int status) {
        DoseTask task = new DoseTask();
        task.setId(System.nanoTime());
        task.setElderId(1L);
        task.setPlanId(planId);
        task.setDueDate(day);
        task.setDueTime(LocalTime.parse(time));
        task.setStatus(status);
        return task;
    }

    @Test
    @DisplayName("没有台账时按计划推算，与旧口径一致")
    void fallsBackToPlanWhenLedgerEmpty() {
        List<MedicationPlan> plans = List.of(plan(1L, "08:00:00"), plan(2L, "20:00:00"));
        DoseLedger.Due due = DoseLedger.dueBetween(plans, List.of(), D3, TODAY);
        assertEquals(6, due.count(), "3 天 × 每天 2 顿");
        assertEquals(6, due.fromPlan());
        assertEquals(0, due.fromLedger());
        assertEquals("plan_estimate", due.source());
    }

    @Test
    @DisplayName("台账存在时以台账为准：停了一种药，历史分母不跟着变")
    void ledgerWinsOverCurrentPlan() {
        // 历史上当天只有 1 顿（晚上那种药是后来才加的），现在计划已是 2 顿
        List<MedicationPlan> plans = List.of(plan(1L, "08:00:00"), plan(2L, "20:00:00"));
        List<DoseTask> tasks = List.of(task(1L, D3, "08:00:00", DoseTask.STATUS_TAKEN));

        DoseLedger.Due due = DoseLedger.dueBetween(plans, tasks, D3, D3.plusDays(1));
        assertEquals(1, due.count());
        assertEquals(1, due.fromLedger());
        assertEquals(0, due.fromPlan());
        assertEquals("ledger", due.source());
    }

    @Test
    @DisplayName("部分日期有台账时逐日回退，来源标为 mixed")
    void mixesLedgerAndPlanPerDay() {
        List<MedicationPlan> plans = List.of(plan(1L, "08:00:00"));
        List<DoseTask> tasks = List.of(task(1L, D2, "08:00:00", DoseTask.STATUS_TAKEN));

        // D3 没台账 → 推算 1；D2 有台账 → 1；D1 没台账 → 1
        DoseLedger.Due due = DoseLedger.dueBetween(plans, tasks, D3, TODAY);
        assertEquals(3, due.count());
        assertEquals(1, due.fromLedger());
        assertEquals(2, due.fromPlan());
        assertEquals("mixed", due.source());
    }

    @Test
    @DisplayName("已取消的剂次不计入应服：停用计划后分母要跟着减少")
    void cancelledDosesAreExcluded() {
        List<MedicationPlan> plans = List.of(plan(1L, "08:00:00"));
        List<DoseTask> tasks = List.of(
                task(1L, D2, "08:00:00", DoseTask.STATUS_TAKEN),
                task(2L, D2, "20:00:00", DoseTask.STATUS_CANCELLED));

        DoseLedger.Due due = DoseLedger.dueBetween(plans, tasks, D2, D2.plusDays(1));
        assertEquals(1, due.count(), "取消的那顿不算应服");
        assertTrue(due.hasLedger());
    }

    @Test
    @DisplayName("空计划空台账返回 0，不抛异常")
    void emptyInputs() {
        DoseLedger.Due due = DoseLedger.dueBetween(null, null, D3, TODAY);
        assertEquals(0, due.count());
        assertEquals("plan_estimate", due.source());
        assertFalse(due.hasLedger());
    }

    @Test
    @DisplayName("区间反向或为空时返回 0")
    void invalidRange() {
        assertEquals(0, DoseLedger.dueBetween(List.of(plan(1L, "08:00:00")), List.of(),
                TODAY, TODAY).count());
    }
}
