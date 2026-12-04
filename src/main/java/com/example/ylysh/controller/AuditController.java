package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AuditLog;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 家属端安全审计日志查询：仅家属账号可访问（由 AuthInterceptor 统一隔离）。
 * <p>
 * 行级隔离：只返回当前账号本人的操作，以及与本人绑定老人相关的记录。
 */
@RestController
@RequestMapping("/api/audit")
@RequiredArgsConstructor
public class AuditController {

    private final AuditLogService auditLogService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    /**
     * 最近审计记录，支持按动作关键字过滤。
     *
     * @param action 动作关键字，如 photo、work_order、secret
     * @param limit  返回条数，默认 50，最大 200
     */
    @GetMapping("/list")
    public Result<List<AuditLog>> list(@RequestParam(required = false) String action,
                                       @RequestParam(defaultValue = "50") int limit) {
        int safeLimit = Math.min(200, Math.max(1, limit));
        boolean hasAction = action != null && !action.isBlank();
        Long userId = UserContext.getUserId();
        List<Long> elderIds = familyElderService.elderIdsOf(userId);
        List<AuditLog> logs = auditLogService.list(Wrappers.<AuditLog>lambdaQuery()
                .and(scope -> {
                    scope.eq(AuditLog::getUserId, userId);
                    if (!elderIds.isEmpty()) {
                        scope.or().in(AuditLog::getElderId, elderIds);
                    }
                })
                .like(hasAction, AuditLog::getAction, hasAction ? action.trim() : "")
                .orderByDesc(AuditLog::getCreateTime)
                .last("LIMIT " + safeLimit));
        return Result.ok(logs);
    }

    /**
     * 谁访问过我父母的数据：只返回他人对已绑定老人发起的敏感操作，用于家庭内部知情与追责。
     */
    @GetMapping("/elder-access")
    public Result<List<Map<String, Object>>> elderAccess(@RequestParam(required = false) Long elderId,
                                                         @RequestParam(defaultValue = "50") int limit) {
        Long userId = UserContext.getUserId();
        List<Long> elderIds = familyElderService.elderIdsOf(userId);
        if (elderIds.isEmpty()) {
            return Result.ok(List.of());
        }
        List<Long> scope = elderId != null && elderIds.contains(elderId) ? List.of(elderId) : elderIds;
        Map<Long, String> elderNames = elderService.listByIds(scope).stream()
                .collect(Collectors.toMap(Elder::getId, Elder::getName, (a, b) -> a));
        int safeLimit = Math.min(200, Math.max(1, limit));
        List<AuditLog> logs = auditLogService.list(Wrappers.<AuditLog>lambdaQuery()
                .in(AuditLog::getElderId, scope)
                .ne(AuditLog::getUserId, userId)
                .orderByDesc(AuditLog::getCreateTime)
                .last("LIMIT " + safeLimit));
        List<Map<String, Object>> items = new ArrayList<>();
        for (AuditLog log : logs) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", log.getId());
            item.put("elderId", log.getElderId());
            item.put("elderName", elderNames.getOrDefault(log.getElderId(), "—"));
            item.put("action", log.getAction());
            item.put("actionText", actionText(log.getAction()));
            item.put("operator", operatorName(log));
            item.put("role", log.getRole());
            item.put("detail", log.getDetail());
            item.put("createTime", log.getCreateTime());
            items.add(item);
        }
        return Result.ok(items);
    }

    private String operatorName(AuditLog log) {
        if (log.getUsername() != null && !log.getUsername().isBlank()) {
            return log.getUsername();
        }
        return "community".equals(log.getRole()) ? "社区工作人员" : "其他账号";
    }

    private String actionText(String action) {
        if (action == null) {
            return "查看数据";
        }
        if (action.startsWith("record.photo")) {
            return "查看服药照片";
        }
        if (action.startsWith("record")) {
            return "查看用药记录";
        }
        if (action.startsWith("location")) {
            return "查看定位轨迹";
        }
        if (action.startsWith("iot.device.secret")) {
            return "查看设备密钥";
        }
        if (action.startsWith("family.")) {
            return "家庭成员操作";
        }
        if (action.startsWith("risk")) {
            return "查看风险与工单";
        }
        return "查看敏感数据";
    }
}
