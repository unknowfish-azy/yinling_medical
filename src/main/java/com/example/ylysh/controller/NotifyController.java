package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.NotifyPreviewRequest;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.entity.NotifyLog;
import com.example.ylysh.entity.NotifyPreference;
import com.example.ylysh.entity.NotifyRoute;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.NotificationService;
import com.example.ylysh.service.NotifyRouteService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 家属端通知设置与收件箱：配置通道、查看回执、确认已知晓。
 */
@RestController
@RequestMapping("/api/notify")
@RequiredArgsConstructor
public class NotifyController {

    private final NotificationService notificationService;
    private final FamilyUserService familyUserService;
    private final NotifyRouteService notifyRouteService;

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

    /** 通知收件箱：按业务键聚合多通道，返回回执状态 */
    @GetMapping("/inbox")
    public Result<List<Map<String, Object>>> inbox(@RequestParam(defaultValue = "30") int limit,
                                                   @RequestParam(defaultValue = "false") boolean unread) {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号访问通知收件箱");
        }
        return Result.ok(notificationService.inbox(userId, limit, unread));
    }

    /** 未回执通知数量，用于顶部角标 */
    @GetMapping("/unread-count")
    public Result<Map<String, Object>> unreadCount() {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号访问通知收件箱");
        }
        return Result.ok(Map.of("count", notificationService.unreadCount(userId)));
    }

    /** 家属点击「我已知晓」，同一业务键下全部通道一并回执 */
    @PostMapping("/{id}/ack")
    public Result<Map<String, Object>> ack(@PathVariable Long id) {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号确认通知");
        }
        int count = notificationService.ack(userId, id, currentNickname());
        return Result.ok(Map.of("count", count));
    }

    /** 一键确认全部未读通知 */
    @PostMapping("/ack-all")
    public Result<Map<String, Object>> ackAll() {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号确认通知");
        }
        return Result.ok(Map.of("count", notificationService.ackAll(userId, currentNickname())));
    }

    /** 当前家属的通知路由：首次访问自动补齐一套默认路由 */
    @GetMapping("/routes")
    public Result<List<NotifyRoute>> routes() {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号访问通知路由");
        }
        return Result.ok(notifyRouteService.listForUser(userId));
    }

    /** 新增（不传 id）或修改（传 id）通知路由 */
    @PostMapping("/routes")
    public Result<NotifyRoute> saveRoute(@RequestBody NotifyRoute body) {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号访问通知路由");
        }
        try {
            return Result.ok(notifyRouteService.save(userId, body));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    @DeleteMapping("/routes/{id}")
    public Result<Map<String, Object>> deleteRoute(@PathVariable Long id) {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号访问通知路由");
        }
        try {
            notifyRouteService.delete(userId, id);
            return Result.ok(Map.of("deleted", true));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 路由诊断预览：只读，不发送也不增加规则命中计数 */
    @PostMapping("/preview")
    public Result<Map<String, Object>> preview(@Valid @RequestBody NotifyPreviewRequest body) {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号进行通知诊断");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("bizKey", body.bizKey());
        payload.put("eventType", body.eventType());
        payload.put("severity", body.severity());
        payload.put("title", body.title());
        payload.put("content", body.content());
        payload.put("elderId", body.elderId());
        return Result.ok(notificationService.preview(userId, payload));
    }

    /** 近 7 天通知链路诊断：发送、拦截、节流与路由分布 */
    @GetMapping("/diagnose")
    public Result<Map<String, Object>> diagnose() {
        Long userId = UserContext.getUserId();
        if (!isFamily(userId)) {
            return Result.fail("请使用家属账号查看通知诊断");
        }
        return Result.ok(notificationService.diagnose(userId));
    }

    private String currentNickname() {
        FamilyUser user = familyUserService.getById(UserContext.getUserId());
        if (user == null) {
            return "家属";
        }
        return user.getNickname() == null || user.getNickname().isBlank()
                ? user.getUsername() : user.getNickname();
    }

    private boolean isFamily(Long userId) {
        return userId != null && UserContext.ROLE_FAMILY.equals(UserContext.getRole());
    }
}
