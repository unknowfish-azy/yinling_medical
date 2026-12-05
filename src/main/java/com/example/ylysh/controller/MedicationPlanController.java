package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.MedicationPlanVersion;
import com.example.ylysh.service.DrugInteractionService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.MedicationStockService;
import com.example.ylysh.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
    private final NotificationService notificationService;

    /**
     * 新增用药计划：只允许为当前家属绑定的老人创建，只读成员不可写。
     */
    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody MedicationPlan plan) {
        List<Long> boundElderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (plan.getElderId() == null || !boundElderIds.contains(plan.getElderId())) {
            return Result.fail("只能为已绑定的老人创建用药计划");
        }
        if (!familyElderService.canWrite(UserContext.getUserId(), plan.getElderId())) {
            return Result.fail("只读成员不能修改用药计划");
        }
        MedicationPlanService.CreateResult result;
        try {
            result = medicationPlanService.createIfAbsent(plan);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
        MedicationPlan saved = result.plan();
        if (result.created()) {
            // 计划变更同步给其他家属，避免多人照护时各自按旧计划提醒
            notificationService.notifyElderFamily(saved.getElderId(), NotificationService.SEVERITY_WARNING,
                    "plan:create:" + saved.getId(), "用药计划变更",
                    "新增用药计划：" + saved.getMedicineName()
                            + (saved.getDosage() == null ? "" : " " + saved.getDosage())
                            + "，请其他家属同步知悉。");
        }
        return Result.ok(Map.of(
                "id", saved.getId(),
                "created", result.created(),
                "duplicate", !result.created(),
                "medicineName", saved.getMedicineName()
        ));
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
     * 在服药物安全视图：在服清单 + 两两冲突 + 可执行的错开建议（单老人明细）。
     */
    @GetMapping("/safety-view")
    public Result<Map<String, Object>> safetyView(@RequestParam Long elderId) {
        List<Long> boundElderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (!boundElderIds.contains(elderId)) {
            return Result.fail("只能查看已绑定老人的用药安全");
        }
        return Result.ok(drugInteractionService.safetyView(elderId));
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

    /**
     * 历史版本列表：按版本号倒序，包含每次变更的快照与操作人。
     */
    @GetMapping("/{id}/versions")
    public Result<List<MedicationPlanVersion>> versions(@PathVariable Long id) {
        if (!bound(id)) {
            return Result.fail("只能查看已绑定老人的用药计划版本");
        }
        return Result.ok(medicationPlanService.versions(id));
    }

    /**
     * 指定版本快照。
     */
    @GetMapping("/{id}/versions/{version}")
    public Result<MedicationPlanVersion> version(@PathVariable Long id, @PathVariable int version) {
        if (!bound(id)) {
            return Result.fail("只能查看已绑定老人的用药计划版本");
        }
        MedicationPlanVersion row = medicationPlanService.version(id, version);
        if (row == null) {
            return Result.fail("版本不存在");
        }
        return Result.ok(row);
    }

    /**
     * 任意两个版本对比：返回药品、剂量、时间、状态等字段的前后值。
     */
    @GetMapping("/{id}/versions/compare")
    public Result<MedicationPlanService.VersionComparison> compare(@PathVariable Long id,
                                                                   @RequestParam int from,
                                                                   @RequestParam int to) {
        if (!bound(id)) {
            return Result.fail("只能查看已绑定老人的用药计划版本");
        }
        try {
            return Result.ok(medicationPlanService.compareVersions(id, from, to));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    private boolean bound(Long planId) {
        MedicationPlan plan = planId == null ? null : medicationPlanService.getById(planId);
        return plan != null
                && familyElderService.elderIdsOf(UserContext.getUserId()).contains(plan.getElderId());
    }
}
