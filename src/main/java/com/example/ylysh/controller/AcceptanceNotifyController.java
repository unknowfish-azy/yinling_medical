package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AcceptanceNotify;
import com.example.ylysh.service.AcceptanceNotifyService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * 验收通知接口：创建待验收任务、变更验收状态。
 * <p>
 * 逾期扫描已改由 {@code AcceptanceOverdueTask} 定时任务触发，不再对外开放手动触发入口。
 * 全部接口由 {@code AuthInterceptor} 鉴权：服务间令牌或社区/管理员登录态。
 */
@RestController
@RequestMapping("/acapi/acceptance-notify")
@RequiredArgsConstructor
public class AcceptanceNotifyController {

    private final AcceptanceNotifyService service;

    @PostMapping("/create")
    public Result<AcceptanceNotify> create(@RequestBody CreateRequest request) {
        AcceptanceNotify entity = service.create(
                request.getItemName(), request.getSubmitter(), request.getSubmitTime(),
                request.getAttachments(), request.getDueAt(), request.getOperator());
        return Result.ok(entity);
    }

    @PutMapping("/{id}/status")
    public Result<AcceptanceNotify> changeStatus(@PathVariable Long id,
                                           @RequestBody StatusRequest request) {
        String status = request.getStatus();
        if (!ALLOWED_STATUSES.contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "非法的验收状态：" + status + "，仅支持 PENDING/APPROVED/REJECTED");
        }
        String role = UserContext.getRole();
        if (!UserContext.ROLE_COMMUNITY.equals(role)
                && !UserContext.ROLE_ADMIN.equals(role)
                && !UserContext.ROLE_SERVICE.equals(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "验收状态变更仅社区/管理员可操作");
        }
        return Result.ok(service.changeStatus(id, status, request.getOperator()));
    }

    /** 状态变更允许的目标状态，避免任意字符串写入验收记录 */
    private static final Set<String> ALLOWED_STATUSES = Set.of(
            AcceptanceNotify.STATUS_PENDING,
            AcceptanceNotify.STATUS_APPROVED,
            AcceptanceNotify.STATUS_REJECTED);

    @Data
    public static class CreateRequest {
        private String itemName;
        private String submitter;
        @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private LocalDateTime submitTime;
        private String attachments;
        @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private LocalDateTime dueAt;
        /** 操作人，用于审计留痕；缺省由服务记为 system */
        private String operator;
    }

    @Data
    public static class StatusRequest {
        /** 目标状态：PENDING / APPROVED / REJECTED */
        private String status;
        /** 操作人，仅用于审计留痕 */
        private String operator;
    }
}
