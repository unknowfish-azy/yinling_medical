package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.NotifyLog;
import com.example.ylysh.entity.NotifyPreference;
import com.example.ylysh.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 家属端通知设置：配置飞书群机器人 / 短信通道、免打扰时段，并查看发送记录。
 */
@RestController
@RequestMapping("/api/notify")
@RequiredArgsConstructor
public class NotifyController {

    private final NotificationService notificationService;

    @GetMapping("/preference")
    public Result<NotifyPreference> preference() {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号访问通知设置");
        }
        return Result.ok(notificationService.preferenceOf(userId));
    }

    @PutMapping("/preference")
    public Result<NotifyPreference> savePreference(@RequestBody NotifyPreference body) {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号访问通知设置");
        }
        try {
            body.setUserId(userId);
            return Result.ok(notificationService.savePreference(body));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 立即发送一条测试通知，验证 Webhook / 手机号是否可用 */
    @PostMapping("/test")
    public Result<List<Map<String, Object>>> test() {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号访问通知设置");
        }
        return Result.ok(notificationService.test(userId));
    }

    @GetMapping("/logs")
    public Result<List<NotifyLog>> logs(@RequestParam(defaultValue = "20") int limit) {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号访问通知设置");
        }
        return Result.ok(notificationService.recentLogs(userId, limit));
    }

    private boolean isFamily(Long userId) {
        return userId != null && UserContext.ROLE_FAMILY.equals(UserContext.getRole());
    }
}
