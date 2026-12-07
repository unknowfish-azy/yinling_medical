package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.config.JwtUtil;
import com.example.ylysh.dto.request.AdminAuthChangePasswordRequest;
import com.example.ylysh.dto.request.AdminAuthLoginRequest;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.AuditLogService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 管理后台登录：系统管理员使用独立账号，登录后获得 role=admin 的令牌。
 * <p>
 * 连续 5 次密码错误锁定 10 分钟；登录成功与失败都会写入审计。
 */
@RestController
@RequestMapping("/api/admin/auth")
@RequiredArgsConstructor
public class AdminAuthController {

    private static final int MAX_FAILURES = 5;
    private static final long LOCK_MINUTES = 10;

    private final AdminUserService adminUserService;
    private final AuditLogService auditLogService;
    private final JwtUtil jwtUtil;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /** 登录失败计数：单机内存实现，多实例部署时可替换为 Redis */
    private final Map<String, Failure> failures = new ConcurrentHashMap<>();

    @PostMapping("/login")
    public Result<Map<String, Object>> login(@Valid @RequestBody AdminAuthLoginRequest body) {
        String username = body.username() == null ? "" : body.username().trim();
        String password = body.password() == null ? "" : body.password();
        if (username.isEmpty() || password.isEmpty()) {
            return Result.fail("请输入账号和密码");
        }

        Failure failure = failures.get(username);
        if (failure != null && failure.lockedUntil != null
                && failure.lockedUntil.isAfter(LocalDateTime.now())) {
            long remain = java.time.Duration.between(LocalDateTime.now(), failure.lockedUntil).toMinutes() + 1;
            return Result.fail("密码错误次数过多，请 " + remain + " 分钟后再试");
        }

        AdminUser user = adminUserService.findByUsername(username);
        if (user == null || !passwordEncoder.matches(password, user.getPassword())) {
            int count = failure == null ? 1 : failure.count + 1;
            Failure next = new Failure();
            next.count = count;
            if (count >= MAX_FAILURES) {
                next.lockedUntil = LocalDateTime.now().plusMinutes(LOCK_MINUTES);
                next.count = 0;
            }
            failures.put(username, next);
            auditLogService.recordAs("admin", null, username, "admin.login.failed", "admin_user", null,
                    "管理员登录失败：账号或密码错误");
            if (next.lockedUntil != null) {
                return Result.fail("密码错误次数过多，账号已锁定 " + LOCK_MINUTES + " 分钟");
            }
            return Result.fail("账号或密码错误");
        }
        if (Integer.valueOf(0).equals(user.getStatus())) {
            auditLogService.recordAs("admin", user.getId(), user.getUsername(), "admin.login.failed",
                    "admin_user", user.getId(), "管理员登录失败：账号已停用");
            return Result.fail("该管理员账号已停用");
        }

        failures.remove(username);
        AdminUser update = new AdminUser();
        update.setId(user.getId());
        update.setLastLoginAt(LocalDateTime.now());
        adminUserService.updateById(update);
        auditLogService.recordAs("admin", user.getId(), user.getUsername(), "admin.login",
                "admin_user", user.getId(), "管理员登录成功");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", jwtUtil.generateAdmin(user.getId(), user.getUsername()));
        data.put("user", profile(user));
        return Result.ok(data);
    }

    /**
     * 管理员修改自己的密码。
     */
    @PutMapping("/password")
    public Result<Void> changePassword(@Valid @RequestBody AdminAuthChangePasswordRequest body) {
        AdminUser user = adminUserService.getById(UserContext.getUserId());
        if (user == null) {
            return Result.fail("账号不存在");
        }
        String oldPassword = body.oldPassword() == null ? "" : body.oldPassword();
        String newPassword = body.newPassword() == null ? "" : body.newPassword();
        if (!passwordEncoder.matches(oldPassword, user.getPassword())) {
            return Result.fail("原密码不正确");
        }
        if (newPassword.length() < 8) {
            return Result.fail("新密码至少 8 位");
        }
        if (passwordEncoder.matches(newPassword, user.getPassword())) {
            return Result.fail("新密码不能与原密码相同");
        }
        AdminUser update = new AdminUser();
        update.setId(user.getId());
        update.setPassword(passwordEncoder.encode(newPassword));
        adminUserService.updateById(update);
        auditLogService.record("admin.password.change", "admin_user", user.getId(), "管理员修改了登录密码");
        return Result.ok();
    }

    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        AdminUser user = adminUserService.getById(UserContext.getUserId());
        if (user == null) {
            return Result.fail("账号不存在");
        }
        return Result.ok(profile(user));
    }

    private Map<String, Object> profile(AdminUser user) {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", user.getId());
        profile.put("username", user.getUsername());
        profile.put("realName", user.getRealName());
        profile.put("lastLoginAt", user.getLastLoginAt());
        return profile;
    }

    private static class Failure {
        private int count;
        private LocalDateTime lockedUntil;
    }
}
