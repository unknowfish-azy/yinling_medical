package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.service.DrugInteractionService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.MedicationStockService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 用药计划接口（家属端，需登录；数据按绑定关系隔离）。
 */
@RestController
@RequestMapping("/api/medication-plan")
@RequiredArgsConstructor
public class MedicationPlanController {

    private final MedicationPlanService medicationPlanService;
    private final FamilyElderService familyElderService;
    private final DrugInteractionService drugInteractionService;
    private final MedicationStockService medicationStockService;

    /**
     * 新增用药计划：只允许为当前家属绑定的老人创建。
     */
    @PostMapping
    public Result<Long> create(@RequestBody MedicationPlan plan) {
        List<Long> boundElderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (plan.getElderId() == null || !boundElderIds.contains(plan.getElderId())) {
            return Result.fail("只能为已绑定的老人创建用药计划");
        }
        if (plan.getStatus() == null) {
            plan.setStatus(1);
        }
        medicationPlanService.save(plan);
        return Result.ok(plan.getId());
    }

    /**
     * 用药计划列表：默认返回所有已绑定老人的计划，可按老人ID过滤。
     */
    @GetMapping("/list")
    public Result<List<MedicationPlan>> list(@RequestParam(required = false) Long elderId) {
        List<Long> boundElderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderId != null) {
            if (!boundElderIds.contains(elderId)) {
                return Result.ok(List.of());
            }
            return Result.ok(medicationPlanService.listByElderId(elderId));
        }
        return Result.ok(medicationPlanService.listByElderIds(boundElderIds));
    }

    /**
     * 用药冲突检测：返回拟新增药品与该老人已启用计划之间的相互作用提示。
     */
    @GetMapping("/conflict-check")
    public Result<Map<String, Object>> conflictCheck(@RequestParam Long elderId,
                                                     @RequestParam(required = false) String medicineName) {
        List<Long> boundElderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (!boundElderIds.contains(elderId)) {
            return Result.fail("只能检测已绑定老人的用药计划");
        }
        return Result.ok(drugInteractionService.check(elderId, medicineName));
    }

    /**
     * 全部在用药品的安全体检：对绑定老人的启用计划两两比对，主动发现已存在的冲突。
     */
    @GetMapping("/conflict-overview")
    public Result<List<Map<String, Object>>> conflictOverview() {
        return Result.ok(drugInteractionService.overview(
                familyElderService.elderIdsOf(UserContext.getUserId())));
    }

    /**
     * 低库存药品列表：按剩余库存与每日用量预测可用天数，默认阈值 5 天。
     */
    @GetMapping("/stock-alerts")
    public Result<List<Map<String, Object>>> stockAlerts(
            @RequestParam(defaultValue = "5") int threshold) {
        int safeThreshold = Math.min(30, Math.max(1, threshold));
        return Result.ok(medicationStockService.alerts(
                familyElderService.elderIdsOf(UserContext.getUserId()), safeThreshold));
    }

    /**
     * 低库存药品一键转社区补药工单，24 小时内同老人已建单时复用原工单。
     */
    @PostMapping("/stock-alert/work-order")
    public Result<Map<String, Object>> createRefillOrder(@RequestParam Long elderId,
                                                         @RequestParam String medicineName) {
        List<Long> boundElderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (!boundElderIds.contains(elderId)) {
            return Result.fail("只能为已绑定的老人创建补药工单");
        }
        Map<String, Object> data = medicationStockService.createRefillOrder(elderId, medicineName);
        if (data == null) {
            return Result.fail("未找到该药品的库存信息");
        }
        return Result.ok(data);
    }
}
