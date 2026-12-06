package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CaregiverAuthorization;
import com.example.ylysh.entity.MedicationEvent;
import com.example.ylysh.service.AuthorizationService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.MedicationEventService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用药事实事件只读接口。
 * <p>
 * 不提供 POST：事实由服务端在确认/漏服/取消等业务节点写入，避免客户端伪造“已服药”。
 */
@RestController
@RequestMapping("/api/medication-events")
@RequiredArgsConstructor
public class MedicationEventController {

    private final MedicationEventService eventService;
    private final DoseTaskService doseTaskService;
    private final AuthorizationService authorizationService;

    /** 老人用药事实时间线；默认最近 30 天 */
    @GetMapping("/timeline")
    public Result<List<MedicationEvent>> timeline(
            @RequestParam Long elderId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to) {
        if (!canRead(elderId)) {
            return Result.fail("只能查看已绑定老人的用药事实");
        }
        return Result.ok(eventService.timeline(elderId, from, to));
    }

    /** 单个剂次的事件回放 */
    @GetMapping("/dose/{doseTaskId}")
    public Result<List<MedicationEvent>> doseTimeline(@PathVariable Long doseTaskId) {
        Long elderId = doseTaskService.elderIdOf(doseTaskId);
        if (elderId == null) {
            return Result.fail("该剂次不存在");
        }
        if (!canRead(elderId)) {
            return Result.fail("只能查看已绑定老人的用药事实");
        }
        return Result.ok(eventService.timelineOfDose(doseTaskId));
    }

    /** 某剂次是否已由可核验来源确认服药 */
    @GetMapping("/dose/{doseTaskId}/confirmation")
    public Result<Map<String, Object>> confirmation(@PathVariable Long doseTaskId) {
        Long elderId = doseTaskService.elderIdOf(doseTaskId);
        if (elderId == null) {
            return Result.fail("该剂次不存在");
        }
        if (!canRead(elderId)) {
            return Result.fail("只能查看已绑定老人的用药事实");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("doseTaskId", doseTaskId);
        data.put("confirmed", eventService.confirmedTaken(doseTaskId));
        data.put("verificationStatus", eventService.latestVerificationStatus(doseTaskId));
        return Result.ok(data);
    }

    private boolean canRead(Long elderId) {
        return authorizationService.canAccessAndAudit(UserContext.getUserId(), UserContext.getRole(),
                elderId, CaregiverAuthorization.DOMAIN_MEDICATION,
                CaregiverAuthorization.ACTION_READ, "medication_event", null);
    }
}