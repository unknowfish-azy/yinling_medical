package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 用药库存与补药提醒：按「剩余库存 ÷ 每日用量」预测可用天数。
 * 同一老人同名的多条计划视为同一种药的不同提醒时段，日用量为各时段用量之和。
 */
@Service
@RequiredArgsConstructor
public class MedicationStockService {

    /** 24 小时内已生成过补药工单则不再重复建单 */
    private static final int REFILL_DEDUPE_HOURS = 24;

    private final MedicationPlanService medicationPlanService;
    private final ElderService elderService;
    private final CommunityWorkOrderService communityWorkOrderService;

    /**
     * 绑定老人的低库存药品列表，按预计可用天数升序。
     *
     * @param thresholdDays 可用天数小于等于该值时视为需要补药
     */
    public List<Map<String, Object>> alerts(List<Long> elderIds, int thresholdDays) {
        if (elderIds == null || elderIds.isEmpty()) {
            return List.of();
        }
        List<MedicationPlan> plans = medicationPlanService.listByElderIds(elderIds).stream()
                .filter(plan -> Integer.valueOf(MedicationPlan.STATUS_ENABLED).equals(plan.getStatus()))
                .filter(plan -> plan.getStockQuantity() != null)
                .filter(plan -> plan.getMedicineName() != null && !plan.getMedicineName().isBlank())
                .toList();
        if (plans.isEmpty()) {
            return List.of();
        }
        Map<Long, String> elderNames = elderService.listByIds(elderIds).stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));

        Map<String, List<MedicationPlan>> grouped = plans.stream()
                .collect(Collectors.groupingBy(plan -> plan.getElderId() + "|" + plan.getMedicineName(),
                        LinkedHashMap::new, Collectors.toList()));

        List<Map<String, Object>> result = new ArrayList<>();
        for (List<MedicationPlan> group : grouped.values()) {
            MedicationPlan first = group.get(0);
            int unitsPerDose = Math.max(1, first.getUnitsPerDose() == null ? 1 : first.getUnitsPerDose());
            int timesPerDay = group.size();
            int dailyUse = unitsPerDose * timesPerDay;
            int stock = first.getStockQuantity() == null ? 0 : first.getStockQuantity();
            int daysLeft = dailyUse <= 0 ? 0 : stock / dailyUse;
            if (daysLeft > thresholdDays) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("elderId", first.getElderId());
            item.put("elderName", elderNames.getOrDefault(first.getElderId(), "老人" + first.getElderId()));
            item.put("medicineName", first.getMedicineName());
            item.put("stockQuantity", stock);
            item.put("unitsPerDose", unitsPerDose);
            item.put("timesPerDay", timesPerDay);
            item.put("dailyUse", dailyUse);
            item.put("daysLeft", daysLeft);
            item.put("remindTimes", group.stream()
                    .map(plan -> plan.getRemindTime() == null ? "" : plan.getRemindTime().toString())
                    .filter(time -> !time.isBlank())
                    .sorted()
                    .toList());
            result.add(item);
        }
        result.sort(Comparator.comparingInt(item -> ((Number) item.get("daysLeft")).intValue()));
        return result;
    }

    /**
     * 在服药品库存总览：与 {@link #alerts} 只返回「低于阈值」的药不同，
     * 这里每种在服药都返回一行，未登记库存的也保留并标注，用于回答「药都还剩多少」。
     * <p>
     * 同名的多条计划视为同一味药的不同服药时段，剩余库存取首条记录，日用量为各时段之和。
     * 返回按预计可用天数升序，未登记库存的排最后。
     */
    public List<Map<String, Object>> stockOverview(Long elderId) {
        if (elderId == null) {
            return List.of();
        }
        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId).stream()
                .filter(plan -> Integer.valueOf(MedicationPlan.STATUS_ENABLED).equals(plan.getStatus()))
                .filter(plan -> plan.getMedicineName() != null && !plan.getMedicineName().isBlank())
                .toList();
        if (plans.isEmpty()) {
            return List.of();
        }
        Map<String, List<MedicationPlan>> grouped = plans.stream()
                .collect(Collectors.groupingBy(MedicationPlan::getMedicineName,
                        LinkedHashMap::new, Collectors.toList()));

        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, List<MedicationPlan>> entry : grouped.entrySet()) {
            List<MedicationPlan> group = entry.getValue();
            MedicationPlan first = group.get(0);
            int unitsPerDose = Math.max(1, first.getUnitsPerDose() == null ? 1 : first.getUnitsPerDose());
            int timesPerDay = group.size();
            int dailyUse = unitsPerDose * timesPerDay;
            Integer stock = first.getStockQuantity();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("elderId", elderId);
            item.put("medicineName", entry.getKey());
            item.put("dosage", first.getDosage());
            item.put("stockRegistered", stock != null);
            item.put("stockQuantity", stock);
            item.put("unitsPerDose", unitsPerDose);
            item.put("timesPerDay", timesPerDay);
            item.put("dailyUse", dailyUse);
            item.put("daysLeft", stock == null || dailyUse <= 0 ? null : stock / dailyUse);
            item.put("remindTimes", group.stream()
                    .map(plan -> plan.getRemindTime() == null ? "" : plan.getRemindTime().toString())
                    .filter(time -> !time.isBlank())
                    .sorted()
                    .toList());
            item.put("planIds", group.stream()
                    .map(MedicationPlan::getId)
                    .filter(java.util.Objects::nonNull)
                    .toList());
            result.add(item);
        }
        result.sort(Comparator.comparingInt(item -> item.get("daysLeft") == null
                ? Integer.MAX_VALUE : ((Number) item.get("daysLeft")).intValue()));
        return result;
    }

    /**
     * 为低库存药品创建社区补药工单；24 小时内已有未完成工单时直接复用。
     *
     * @return 工单信息与 alreadyCreated 标记，老人或药品不存在时返回 null
     */
    public Map<String, Object> createRefillOrder(Long elderId, String medicineName) {
        Elder elder = elderService.getById(elderId);
        if (elder == null || medicineName == null || medicineName.isBlank()) {
            return null;
        }
        List<Map<String, Object>> alerts = alerts(List.of(elderId), Integer.MAX_VALUE);
        Map<String, Object> alert = alerts.stream()
                .filter(item -> medicineName.equals(item.get("medicineName")))
                .findFirst()
                .orElse(null);
        if (alert == null) {
            return null;
        }

        LocalDateTime since = LocalDateTime.now().minusHours(REFILL_DEDUPE_HOURS);
        CommunityWorkOrder existing = communityWorkOrderService.list(Wrappers.<CommunityWorkOrder>lambdaQuery()
                        .eq(CommunityWorkOrder::getElderId, elderId)
                        .eq(CommunityWorkOrder::getSource, "pharmacy")
                        .ne(CommunityWorkOrder::getStatus, 2)
                        .ge(CommunityWorkOrder::getCreateTime, since)
                        .orderByDesc(CommunityWorkOrder::getCreateTime)
                        .last("LIMIT 1"))
                .stream()
                .findFirst()
                .orElse(null);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("medicineName", medicineName);
        data.put("daysLeft", alert.get("daysLeft"));
        if (existing != null) {
            data.put("orderId", existing.getId());
            data.put("orderNo", existing.getOrderNo());
            data.put("assigneeName", existing.getAssigneeName());
            data.put("slaMinutes", existing.getSlaMinutes());
            data.put("alreadyCreated", true);
            return data;
        }

        String content = "药品《" + medicineName + "》剩余 " + alert.get("stockQuantity")
                + "，按每日 " + alert.get("dailyUse") + " 的用量预计仅可维持 "
                + alert.get("daysLeft") + " 天，请协助家属联系药店或代购补药。";
        CommunityWorkOrder order = communityWorkOrderService.createOrder(elderId, elder.getName(),
                elder.getPhone(), "pharmacy", "补药提醒：" + elder.getName() + " " + medicineName,
                content, "low");
        data.put("orderId", order.getId());
        data.put("orderNo", order.getOrderNo());
        data.put("assigneeName", order.getAssigneeName());
        data.put("slaMinutes", order.getSlaMinutes());
        data.put("alreadyCreated", false);
        return data;
    }
}
