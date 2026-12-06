package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CaregiverAuthorization;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.service.AuthorizationService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.MedicationPlanService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 应服剂次台账接口：家属端看「这几天该吃几顿、吃了几顿」，并可手工补记。
 * <p>
 * 为什么单独做一个接口而不是复用 /api/medication-plan：
 * 计划回答"以后每天怎么吃"，台账回答"这一天这一顿到底算不算"。
 * 两个概念混在一条接口里，前端迟早会把计划条数当成应服次数——那正是这次要修的问题。
 */
@Slf4j
@RestController
@RequestMapping("/api/dose-task")
@RequiredArgsConstructor
public class DoseTaskController {

    private final DoseTaskService doseTaskService;
    private final MedicationPlanService medicationPlanService;
    private final AuthorizationService authorizationService;

    /**
     * 近 N 天应服日历：每天的应服/已服/漏服与逐条明细。
     */
    @GetMapping("/board")
    public Result<Map<String, Object>> board(@RequestParam Long elderId,
                                             @RequestParam(defaultValue = "7") int days) {
        if (!canRead(elderId, "dose_task", String.valueOf(elderId))) {
            return Result.fail("只能查看已绑定老人的应服记录");
        }
        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId);
        return Result.ok(doseTaskService.board(elderId, plans, days));
    }

    /**
     * 手工物化未来几天的剂次：换药、改时间后想让日历立刻对齐时调用。
     */
    @PostMapping("/materialize")
    public Result<Map<String, Object>> materialize(@RequestParam Long elderId,
                                                   @RequestParam(defaultValue = "8") int days) {
        if (!canWrite(elderId, "dose_task", String.valueOf(elderId))) {
            return Result.fail("无权为该老人修改应服记录");
        }
        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId);
        int created = doseTaskService.materializeForElder(elderId, plans, days);
        return Result.ok(Map.of("created", created, "days", days,
                "rule", "按当前启用计划展开；唯一键去重，可重复调用"));
    }

    /**
     * 人工补记：status=1 已服，status=3 跳过。
     */
    @PostMapping("/{id}/mark")
    public Result<Map<String, Object>> mark(@PathVariable Long id, @RequestParam int status) {
        if (status != 1 && status != 3) {
            return Result.fail("只能标记为已服(1)或跳过(3)");
        }
        // 归属校验必须在这里做：markManual 只按 dose_task.id 条件更新，
        // 少了这一步任何家属都能顺序遍历 id 改掉别人老人的剂次，等于篡改其依从率
        Long elderId = doseTaskService.elderIdOf(id);
        if (elderId == null) {
            return Result.fail("该剂次不存在、已取消或已确认，无法修改");
        }
        if (!canWrite(elderId, "dose_task", String.valueOf(id))) {
            return Result.fail("无权修改该老人的应服记录");
        }
        boolean ok = doseTaskService.markManual(id, status);
        if (!ok) {
            return Result.fail("该剂次不存在、已取消或已确认，无法修改");
        }
        return Result.ok(Map.of("id", id, "status", status,
                "statusText", DoseTaskService.statusText(status)));
    }

    /**
     * 指定日期区间明细，供后续趋势图使用。
     */
    @GetMapping("/list")
    public Result<List<Map<String, Object>>> list(@RequestParam Long elderId,
                                                  @RequestParam(defaultValue = "7") int days) {
        if (!canRead(elderId, "dose_task", String.valueOf(elderId))) {
            return Result.fail("只能查看已绑定老人的应服记录");
        }
        LocalDate today = LocalDate.now();
        int window = Math.min(30, Math.max(1, days));
        List<Map<String, Object>> items = doseTaskService
                .listBetween(elderId, today.minusDays(window - 1L), today.plusDays(1))
                .stream()
                .map(task -> {
                    Map<String, Object> one = new java.util.LinkedHashMap<>();
                    one.put("id", task.getId());
                    one.put("date", task.getDueDate().toString());
                    one.put("time", task.getDueTime() == null ? null : task.getDueTime().toString());
                    one.put("medicine", task.getMedicineName());
                    one.put("dosage", task.getDosage());
                    one.put("status", task.getStatus());
                    one.put("statusText", DoseTaskService.statusText(task.getStatus()));
                    one.put("recordId", task.getRecordId());
                    return one;
                })
                .toList();
        return Result.ok(items);
    }

    private boolean canRead(Long elderId, String resourceType, String resourceId) {
        return authorizationService.canAccessAndAudit(UserContext.getUserId(), UserContext.getRole(),
                elderId, CaregiverAuthorization.DOMAIN_MEDICATION,
                CaregiverAuthorization.ACTION_READ, resourceType, resourceId);
    }

    private boolean canWrite(Long elderId, String resourceType, String resourceId) {
        return authorizationService.canAccessAndAudit(UserContext.getUserId(), UserContext.getRole(),
                elderId, CaregiverAuthorization.DOMAIN_MEDICATION,
                CaregiverAuthorization.ACTION_WRITE, resourceType, resourceId);
    }
}
