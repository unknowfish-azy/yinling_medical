package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MedicationPlanDuplicatesTest {

    @Test
    void treatsDifferentDosageFormsAsSameDrug() {
        MedicationPlan existing = plan("阿司匹林肠溶片", "08:00:00", MedicationPlan.STATUS_ENABLED);
        MedicationPlan candidate = plan("阿司匹林", "08:00:00", MedicationPlan.STATUS_ENABLED);

        assertThat(MedicationPlanDuplicates.findActiveDuplicate(List.of(existing), candidate))
                .contains(existing);
    }

    @Test
    void allowsSameDrugAtDifferentTime() {
        MedicationPlan existing = plan("二甲双胍", "08:00:00", MedicationPlan.STATUS_ENABLED);
        MedicationPlan candidate = plan("二甲双胍", "20:00:00", MedicationPlan.STATUS_ENABLED);

        assertThat(MedicationPlanDuplicates.findActiveDuplicate(List.of(existing), candidate)).isEmpty();
    }

    @Test
    void ignoresDisabledAndDeletedPlans() {
        MedicationPlan disabled = plan("二甲双胍", "08:00:00", MedicationPlan.STATUS_DISABLED);
        MedicationPlan candidate = plan("二甲双胍", "08:00:00", MedicationPlan.STATUS_ENABLED);

        assertThat(MedicationPlanDuplicates.findActiveDuplicate(List.of(disabled), candidate)).isEmpty();
    }

    @Test
    void rejectsMissingRequiredFields() {
        MedicationPlan plan = plan(" ", "08:00:00", MedicationPlan.STATUS_ENABLED);
        assertThatThrownBy(() -> MedicationPlanDuplicates.validate(plan))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("药品名称");

        MedicationPlan noTime = plan("二甲双胍", null, MedicationPlan.STATUS_ENABLED);
        assertThatThrownBy(() -> MedicationPlanDuplicates.validate(noTime))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("提醒时间");
    }

    private MedicationPlan plan(String name, String time, int status) {
        MedicationPlan plan = new MedicationPlan();
        plan.setElderId(1L);
        plan.setMedicineName(name);
        plan.setRemindTime(time == null ? null : LocalTime.parse(time));
        plan.setStatus(status);
        plan.setUnitsPerDose(1);
        return plan;
    }
}