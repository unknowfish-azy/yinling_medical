package com.example.ylysh.service;

import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.entity.MedicationPlan;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 用药计划重复校验：页面、语音、智能体、MCP 共用同一口径。
 * <p>
 * 同一老人、同一归一化药名、同一提醒时间，只允许存在一条启用计划。
 * 归一化复用 {@link DrugCatalog#normalize(String)}，避免“阿司匹林/拜阿司匹灵/阿司匹林肠溶片”
 * 被当成不同药重复写入。
 */
public final class MedicationPlanDuplicates {

    private MedicationPlanDuplicates() {
    }

    public static String normalizeName(String medicineName) {
        return DrugCatalog.normalize(medicineName);
    }

    /** 入口参数校验：所有写路径在落库前都必须通过 */
    public static void validate(MedicationPlan plan) {
        if (plan == null) {
            throw new IllegalArgumentException("用药计划不能为空");
        }
        if (plan.getElderId() == null) {
            throw new IllegalArgumentException("请选择老人");
        }
        if (plan.getMedicineName() == null || plan.getMedicineName().trim().isEmpty()) {
            throw new IllegalArgumentException("请填写药品名称");
        }
        if (plan.getRemindTime() == null) {
            throw new IllegalArgumentException("请选择提醒时间");
        }
        if (plan.getStockQuantity() != null && plan.getStockQuantity() < 0) {
            throw new IllegalArgumentException("库存不能为负数");
        }
        if (plan.getUnitsPerDose() != null && plan.getUnitsPerDose() < 1) {
            throw new IllegalArgumentException("每次用量至少为 1");
        }
        if (plan.getStatus() != null
                && plan.getStatus() != MedicationPlan.STATUS_DISABLED
                && plan.getStatus() != MedicationPlan.STATUS_ENABLED) {
            throw new IllegalArgumentException("计划状态不合法");
        }
    }

    /**
     * 在已有启用计划中查找同一槽位。
     *
     * @param activePlans 同一老人的启用计划（调用方负责按 elderId/status 过滤）
     * @param candidate   待创建计划
     */
    public static Optional<MedicationPlan> findActiveDuplicate(List<MedicationPlan> activePlans,
                                                               MedicationPlan candidate) {
        if (activePlans == null || activePlans.isEmpty() || candidate == null) {
            return Optional.empty();
        }
        String name = normalizeName(candidate.getMedicineName());
        if (name.isEmpty() || candidate.getRemindTime() == null) {
            return Optional.empty();
        }
        return activePlans.stream()
                .filter(Objects::nonNull)
                .filter(item -> item.getStatus() == null || item.getStatus() == MedicationPlan.STATUS_ENABLED)
                .filter(item -> Objects.equals(item.getElderId(), candidate.getElderId()))
                .filter(item -> name.equals(normalizeName(item.getMedicineName())))
                .filter(item -> Objects.equals(item.getRemindTime(), candidate.getRemindTime()))
                .findFirst();
    }
}