package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.entity.AcceptanceNotify;
import com.example.ylysh.service.AcceptanceNotifyService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;

/**
 * 验收通知接口：创建待验收任务、变更验收状态、手动触发逾期扫描。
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
                request.getAttachments(), request.getDueAt());
        return Result.ok(entity);
    }

    @PutMapping("/{id}/status")
    public Result<AcceptanceNotify> changeStatus(@PathVariable Long id,
                                           @RequestParam String status,
                                           @RequestParam(required = false) String operator) {
        return Result.ok(service.changeStatus(id, status, operator));
    }

    @PostMapping("/scan-overdue")
    public Result<Integer> scanOverdue() {
        return Result.ok(service.scanOverdue());
    }

    @Data
    public static class CreateRequest {
        private String itemName;
        private String submitter;
        @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private LocalDateTime submitTime;
        private String attachments;
        @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private LocalDateTime dueAt;
    }
}
