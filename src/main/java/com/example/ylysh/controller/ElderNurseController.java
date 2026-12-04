package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.service.ElderNurseService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 老人端数字护士接口。
 * <p>
 * 仅老人端令牌可访问（AuthInterceptor 按 /api/elder/ 前缀隔离），
 * 所有查询都以当前登录老人为范围，不接受前端传入 elderId。
 */
@RestController
@RequestMapping("/api/elder/nurse")
@RequiredArgsConstructor
public class ElderNurseController {

    private final ElderNurseService elderNurseService;

    /** 首屏情境：问候、今日进度、下一顿、连续天数、未读留言 */
    @GetMapping("/context")
    public Result<Map<String, Object>> context() {
        return Result.ok(elderNurseService.context());
    }

    /** 一次对话：body: { message, sessionId? } */
    @PostMapping("/chat")
    public Result<Map<String, Object>> chat(@RequestBody(required = false) Map<String, Object> body) {
        if (body == null || body.get("message") == null) {
            return Result.fail("请说一句话，我再帮您");
        }
        String message = String.valueOf(body.get("message"));
        String sessionId = body.get("sessionId") == null ? null : String.valueOf(body.get("sessionId"));
        return Result.ok(elderNurseService.chat(message, sessionId));
    }

    /** 延后提醒：body: { recordId, minutes? } */
    @PostMapping("/snooze")
    public Result<Map<String, Object>> snooze(@RequestBody Map<String, Object> body) {
        try {
            return Result.ok(elderNurseService.snooze(toLong(body.get("recordId")), toInt(body.get("minutes"))));
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 主动跳过：body: { recordId, reason? } */
    @PostMapping("/skip")
    public Result<Map<String, Object>> skip(@RequestBody Map<String, Object> body) {
        try {
            String reason = body.get("reason") == null ? null : String.valueOf(body.get("reason"));
            return Result.ok(elderNurseService.skip(toLong(body.get("recordId")), reason));
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 用药后随访：body: { recordId?, uncomfortable, feeling? } */
    @PostMapping("/follow-up")
    public Result<Map<String, Object>> followUp(@RequestBody Map<String, Object> body) {
        boolean uncomfortable = Boolean.TRUE.equals(body.get("uncomfortable"))
                || "true".equalsIgnoreCase(String.valueOf(body.get("uncomfortable")));
        String feeling = body.get("feeling") == null ? null : String.valueOf(body.get("feeling"));
        return Result.ok(elderNurseService.followUp(toLong(body.get("recordId")), uncomfortable, feeling));
    }

    /** 满意度：body: { interactionId, rating 1~3 } */
    @PostMapping("/feedback")
    public Result<Void> feedback(@RequestBody Map<String, Object> body) {
        try {
            elderNurseService.feedback(toLong(body.get("interactionId")), toInt(body.get("rating")));
            return Result.ok();
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 亲情留言：返回最近 5 条并标记已读 */
    @GetMapping("/messages")
    public Result<Map<String, Object>> messages() {
        return Result.ok(elderNurseService.messages());
    }

    private Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Integer toInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
