package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.MedicationPlanVersion;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 用药方案版本差异：把当前计划或两个历史版本之间的字段变化整理成可读列表。
 * <p>
 * 只比较业务字段，不比较版本号、生成时间、操作人等审计字段；
 * 空值与空字符串视为相同，避免数据库默认值造成“伪变更”。
 */
public final class MedicationPlanVersionDiff {

    public record Change(String field, String label, String before, String after) {
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private MedicationPlanVersionDiff() {
    }

    public static List<Change> compare(MedicationPlan before, MedicationPlan after) {
        return compare(Snapshot.of(before), Snapshot.of(after));
    }

    public static List<Change> compare(MedicationPlanVersion before, MedicationPlanVersion after) {
        return compare(Snapshot.of(before), Snapshot.of(after));
    }

    /** 变更字段清单，写入版本表 changed_fields；无变化时返回 null */
    public static String changedFields(List<Change> changes) {
        if (changes == null || changes.isEmpty()) {
            return null;
        }
        return changes.stream().map(Change::field).collect(Collectors.joining(","));
    }

    private static List<Change> compare(Snapshot before, Snapshot after) {
        List<Change> changes = new ArrayList<>();
        add(changes, "medicineName", "药品名称", before.medicineName(), after.medicineName());
        add(changes, "dosage", "单次剂量", before.dosage(), after.dosage());
        add(changes, "remindTime", "提醒时间", before.remindTime(), after.remindTime());
        add(changes, "status", "状态", before.status(), after.status());
        add(changes, "remark", "备注", before.remark(), after.remark());
        add(changes, "stockQuantity", "剩余库存", before.stockQuantity(), after.stockQuantity());
        add(changes, "unitsPerDose", "每次用量", before.unitsPerDose(), after.unitsPerDose());
        add(changes, "effectiveFrom", "生效时间", before.effectiveFrom(), after.effectiveFrom());
        add(changes, "effectiveTo", "失效时间", before.effectiveTo(), after.effectiveTo());
        return changes;
    }

    private static void add(List<Change> changes, String field, String label, String before, String after) {
        if (!before.equals(after)) {
            changes.add(new Change(field, label, before, after));
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String statusText(Integer status) {
        if (status == null) {
            return "";
        }
        if (status == MedicationPlan.STATUS_ENABLED) {
            return "启用";
        }
        if (status == MedicationPlan.STATUS_DISABLED) {
            return "停用";
        }
        if (status == MedicationPlan.STATUS_PENDING_REVIEW) {
            return "待核方";
        }
        if (status == MedicationPlan.STATUS_APPROVED) {
            return "已核方";
        }
        if (status == MedicationPlan.STATUS_REJECTED) {
            return "驳回";
        }
        return String.valueOf(status);
    }

    private static String timeText(LocalTime time) {
        return time == null ? "" : time.format(TIME);
    }

    private static String dateTimeText(LocalDateTime time) {
        return time == null ? "" : time.format(DATE_TIME);
    }

    private static final class Snapshot {
        private final String medicineName;
        private final String dosage;
        private final String remindTime;
        private final String status;
        private final String remark;
        private final String stockQuantity;
        private final String unitsPerDose;
        private final String effectiveFrom;
        private final String effectiveTo;

        private Snapshot(String medicineName, String dosage, String remindTime, String status,
                         String remark, String stockQuantity, String unitsPerDose,
                         String effectiveFrom, String effectiveTo) {
            this.medicineName = medicineName;
            this.dosage = dosage;
            this.remindTime = remindTime;
            this.status = status;
            this.remark = remark;
            this.stockQuantity = stockQuantity;
            this.unitsPerDose = unitsPerDose;
            this.effectiveFrom = effectiveFrom;
            this.effectiveTo = effectiveTo;
        }

        static Snapshot of(MedicationPlan plan) {
            if (plan == null) {
                return new Snapshot("", "", "", "", "", "", "", "", "");
            }
            return new Snapshot(
                    text(plan.getMedicineName()), text(plan.getDosage()), timeText(plan.getRemindTime()),
                    statusText(plan.getStatus()), text(plan.getRemark()), text(plan.getStockQuantity()),
                    text(plan.getUnitsPerDose()), dateTimeText(plan.getEffectiveFrom()),
                    dateTimeText(plan.getEffectiveTo()));
        }

        static Snapshot of(MedicationPlanVersion version) {
            if (version == null) {
                return new Snapshot("", "", "", "", "", "", "", "", "");
            }
            return new Snapshot(
                    text(version.getMedicineName()), text(version.getDosage()), timeText(version.getRemindTime()),
                    statusText(version.getStatus()), text(version.getRemark()), text(version.getStockQuantity()),
                    text(version.getUnitsPerDose()), dateTimeText(version.getEffectiveFrom()),
                    dateTimeText(version.getEffectiveTo()));
        }

        String medicineName() {
            return medicineName;
        }

        String dosage() {
            return dosage;
        }

        String remindTime() {
            return remindTime;
        }

        String status() {
            return status;
        }

        String remark() {
            return remark;
        }

        String stockQuantity() {
            return stockQuantity;
        }

        String unitsPerDose() {
            return unitsPerDose;
        }

        String effectiveFrom() {
            return effectiveFrom;
        }

        String effectiveTo() {
            return effectiveTo;
        }
    }
}