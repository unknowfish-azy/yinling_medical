package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.MedicationPlanVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 版本对比只关注业务字段，忽略审计字段，并把空值与空字符串视为相同。
 */
class MedicationPlanVersionDiffTest {

    @Test
    @DisplayName("剂量、时间、状态变化能被准确定位")
    void shouldDetectBusinessFieldChanges() {
        MedicationPlan before = plan("苯磺酸氨氯地平", "1片", LocalTime.of(8, 0), 1);
        MedicationPlan after = plan("苯磺酸氨氯地平", "2片", LocalTime.of(8, 30), 0);

        List<MedicationPlanVersionDiff.Change> changes = MedicationPlanVersionDiff.compare(before, after);

        assertTrue(changes.stream().anyMatch(c -> c.field().equals("dosage")
                && c.label().equals("单次剂量") && c.after().equals("2片")));
        assertTrue(changes.stream().anyMatch(c -> c.field().equals("remindTime")
                && c.after().equals("08:30:00")));
        assertTrue(changes.stream().anyMatch(c -> c.field().equals("status")
                && c.before().equals("启用") && c.after().equals("停用")));
        assertEquals("dosage,remindTime,status", MedicationPlanVersionDiff.changedFields(changes));
    }

    @Test
    @DisplayName("没有业务变化时不产生差异")
    void shouldReturnNoChangesForSameSnapshot() {
        MedicationPlan before = plan("二甲双胍", "0.5g", LocalTime.of(7, 30), 1);
        MedicationPlan after = plan("二甲双胍", "0.5g", LocalTime.of(7, 30), 1);

        assertTrue(MedicationPlanVersionDiff.compare(before, after).isEmpty());
        assertNull(MedicationPlanVersionDiff.changedFields(List.of()));
    }

    @Test
    @DisplayName("空备注与空字符串不视为变更")
    void shouldTreatNullAndEmptyAsEqual() {
        MedicationPlan before = plan("阿司匹林", "100mg", LocalTime.of(9, 0), 1);
        before.setRemark(null);
        MedicationPlan after = plan("阿司匹林", "100mg", LocalTime.of(9, 0), 1);
        after.setRemark("");

        assertTrue(MedicationPlanVersionDiff.compare(before, after).isEmpty());
    }

    @Test
    @DisplayName("两个历史版本同样可以对比生效时间")
    void shouldCompareHistoryVersions() {
        MedicationPlanVersion from = version(1, LocalDateTime.of(2026, 1, 1, 8, 0));
        MedicationPlanVersion to = version(2, LocalDateTime.of(2026, 6, 1, 8, 0));

        List<MedicationPlanVersionDiff.Change> changes = MedicationPlanVersionDiff.compare(from, to);

        assertEquals(1, changes.size());
        assertEquals("effectiveFrom", changes.get(0).field());
        assertEquals("2026-01-01 08:00:00", changes.get(0).before());
        assertEquals("2026-06-01 08:00:00", changes.get(0).after());
    }

    private MedicationPlan plan(String name, String dosage, LocalTime time, int status) {
        MedicationPlan plan = new MedicationPlan();
        plan.setId(1L);
        plan.setElderId(10L);
        plan.setMedicineName(name);
        plan.setDosage(dosage);
        plan.setRemindTime(time);
        plan.setStatus(status);
        plan.setUnitsPerDose(1);
        plan.setStockQuantity(30);
        return plan;
    }

    private MedicationPlanVersion version(int version, LocalDateTime effectiveFrom) {
        MedicationPlanVersion row = new MedicationPlanVersion();
        row.setPlanId(1L);
        row.setVersion(version);
        row.setMedicineName("苯磺酸氨氯地平");
        row.setDosage("1片");
        row.setRemindTime(LocalTime.of(8, 0));
        row.setStatus(1);
        row.setUnitsPerDose(1);
        row.setEffectiveFrom(effectiveFrom);
        return row;
    }
}