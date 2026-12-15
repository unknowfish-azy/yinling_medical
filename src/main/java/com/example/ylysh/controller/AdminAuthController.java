package com.example.ylysh.controller;

import com.example.ylysh.common.ClientIpUtils;
import com.example.ylysh.common.LoginAttemptGuard;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.config.JwtUtil;
import com.example.ylysh.dto.request.AdminAuthLoginRequest;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.security.token.LoginTokenAssembler;
import com.example.ylysh.security.token.TokenVersionProvider;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.TokenBlacklistService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 管理员登录：仅可访问管理后台，连续失败 5 次锁定 10 分钟。
 * <p>
 * 失败计数改为 {@link LoginAttemptGuard}（可随 APP_SHARED_STATE=redis 多实例共享），
 * 并叠加来源 IP 维度，防分布式撞库。
 */
@RestController
@RequestMapping("/api/admin/auth")
@RequiredArgsConstructor
public class AdminAuthController {

    private final AdminUserService adminUserService;
    private final LoginAttemptGuard loginAttemptGuard;
    private final TokenBlacklistService tokenBlacklistService;
    private final JwtUtil jwtUtil;
    private final LoginTokenAssembler loginTokenAssembler;
    private final TokenVersionProvider tokenVersionProvider;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @PostMapping("/login")
    public Result<Map<String, Object>> login(@Valid @RequestBody AdminAuthLoginRequest body,
                                             HttpServletRequest request) {
        String username = body.username() == null ? "" : body.username().trim();
        String password = body.password() == null ? "" : body.password();
        if (username.isEmpty() || password.isEmpty()) {
            return Result.fail("请输入账号和密码");
        }
        String ip = ClientIpUtils.resolve(request);
        if (loginAttemptGuard.isUserBlocked(username)) {
            return Result.fail("密码错误次数过多，账号已锁定，请 "
                    + (loginAttemptGuard.getLockSeconds() / 60) + " 分钟后再试");
        }
        if (loginAttemptGuard.isIpBlocked(ip)) {
            return Result.fail("当前网络失败次数过多，请稍后再试");
        }

        AdminUser admin = adminUserService.findByUsername(username);
        if (admin == null || !passwordEncoder.matches(password, admin.getPassword())) {
            loginAttemptGuard.recordUserFailure(username);
            loginAttemptGuard.recordIpFailure(ip);
            int left = Math.max(5 - loginAttemptGuard.userFailures(username), 0);
            return Result.fail(left > 0
                    ? "账号或密码错误，还可尝试 " + left + " 次"
                    : "账号或密码错误次数过多，账号已锁定 10 分钟");
        }
        if (Integer.valueOf(0).equals(admin.getStatus())) {
            return Result.fail("该账号已停用，请联系超级管理员");
        }
        loginAttemptGuard.clearUser(username);
        loginAttemptGuard.clearIp(ip);
        AdminUser update = new AdminUser();
        update.setId(admin.getId());
        update.setLastLoginAt(LocalDateTime.now());
        adminUserService.updateById(update);
        return Result.ok(buildLoginResult(admin));
    }

    /**
     * 退出登录：将当前令牌加入黑名单，令牌在剩余有效期内立即失效。
     */
    @PostMapping("/logout")
    public Result<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            try {
                Claims claims = jwtUtil.parse(authorization.substring("Bearer ".length()).trim());
                tokenBlacklistService.revoke(claims);
            } catch (Exception ignored) {
                // 令牌已失效时无需重复吊销
            }
        }
        return Result.ok();
    }

    /**
     * 当前登录的管理员信息。
     */
    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        AdminUser admin = adminUserService.getById(
                com.example.ylysh.common.UserContext.getUserId());
        if (admin == null) {
            return Result.fail("账号不存在");
        }
        return Result.ok(profile(admin));
    }

    /**
     * 修改密码：校验原密码，新密码需至少 8 位且同时包含字母与数字。
     */
    @PutMapping("/password")
    public Result<Void> changePassword(@Valid @RequestBody ChangePasswordRequest body) {
        AdminUser admin = adminUserService.getById(
                com.example.ylysh.common.UserContext.getUserId());
        if (admin == null) {
            return Result.fail("账号不存在");
        }
        String oldPassword = body.getOldPassword() == null ? "" : body.getOldPassword();
        String newPassword = body.getNewPassword() == null ? "" : body.getNewPassword();
        if (!passwordEncoder.matches(oldPassword, admin.getPassword())) {
            return Result.fail("原密码不正确");
        }
        if (newPassword.length() < 8
                || !newPassword.matches(".*[A-Za-z].*") || !newPassword.matches(".*\\d.*")) {
            return Result.fail("新密码至少 8 位，且需同时包含字母和数字");
        }
        if (passwordEncoder.matches(newPassword, admin.getPassword())) {
            return Result.fail("新密码不能与原密码相同");
        }
        admin.setPassword(passwordEncoder.encode(newPassword));
        admin.setUpdatedAt(LocalDateTime.now());
        adminUserService.updateById(admin);
        // 改密后旧令牌全部失效（设计文档 §4.7：版本号递增）
        tokenVersionProvider.bump(UserContext.ROLE_ADMIN, admin.getId());
        return Result.ok();
    }

    private Map<String, Object> buildLoginResult(AdminUser admin) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", jwtUtil.generateAdmin(admin.getId(), admin.getUsername()));
        // 兼容期双写：开关打开时同时下发新格式令牌（app.token.dual-write）
        loginTokenAssembler.append(data, UserContext.ROLE_ADMIN, admin.getId(), admin.getUsername());
        data.put("user", profile(admin));
        return data;
    }

    private Map<String, Object> profile(AdminUser admin) {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", admin.getId());
        profile.put("username", admin.getUsername());
        profile.put("realName", admin.getRealName());
        // 管理员角色固定为 admin（实体无独立角色字段）
        profile.put("role", com.example.ylysh.common.UserContext.ROLE_ADMIN);
        return profile;
    }

    /**
     * 管理员修改密码请求体。
     */
    @Data
    public static class ChangePasswordRequest {
        /** 原密码 */
        private String oldPassword;
        /** 新密码 */
        private String newPassword;
    }
}
