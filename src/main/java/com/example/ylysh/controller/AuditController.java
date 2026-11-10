package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AuditLog;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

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
}
