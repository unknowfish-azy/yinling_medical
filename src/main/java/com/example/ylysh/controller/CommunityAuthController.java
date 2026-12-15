package com.example.ylysh.controller;

import com.example.ylysh.common.ClientIpUtils;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.config.CommunityLoginGuard;
import com.example.ylysh.config.JwtUtil;
import com.example.ylysh.dto.request.CommunityAuthChangePasswordRequest;
import com.example.ylysh.dto.request.CommunityAuthLoginRequest;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.security.token.LoginTokenAssembler;
import com.example.ylysh.security.token.TokenVersionProvider;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.TokenBlacklistService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 社区工作台登录：网格员 / 社区医生使用独立账号，登录后获得 role=community 的令牌。
 */
@RestController
@RequestMapping("/api/community/auth")
@RequiredArgsConstructor
public class CommunityAuthController {

    private final CommunityUserService communityUserService;
    private final JwtUtil jwtUtil;
    private final CommunityLoginGuard loginGuard;
    private final AuditLogService auditLogService;
    private final TokenBlacklistService tokenBlacklistService;
    private final LoginTokenAssembler loginTokenAssembler;
    private final TokenVersionProvider tokenVersionProvider;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /**
     * 社区账号登录：连续失败 5 次锁定 10 分钟，避免弱口令被暴力尝试。
     */
    @PostMapping("/login")
    public Result<Map<String, Object>> login(@Valid @RequestBody CommunityAuthLoginRequest body,
                                             HttpServletRequest request) {
        String username = body.username() == null ? "" : body.username().trim();
        String password = body.password() == null ? "" : body.password();
        if (username.isEmpty() || password.isEmpty()) {
            return Result.fail("请输入账号和密码");
        }
        String ip = ClientIpUtils.resolve(request);
        if (loginGuard.isIpBlocked(ip)) {
            return Result.fail("当前网络失败次数过多，请稍后再试");
        }
        if (loginGuard.isLocked(username)) {
            long minutes = Math.max(loginGuard.remainingSeconds(username) / 60 + 1, 1);
            return Result.fail("密码错误次数过多，账号已锁定，请 " + minutes + " 分钟后再试");
        }
        CommunityUser user = communityUserService.findByUsername(username);
        if (user == null || !passwordEncoder.matches(password, user.getPassword())) {
            loginGuard.recordFailure(username);
            loginGuard.recordIpFailure(ip);
            int left = loginGuard.remainingAttempts(username);
            return Result.fail(left > 0
                    ? "账号或密码错误，还可尝试 " + left + " 次"
                    : "账号或密码错误次数过多，账号已锁定 10 分钟");
        }
        if (Integer.valueOf(0).equals(user.getStatus())) {
            return Result.fail("该账号已停用，请联系社区管理员");
        }
        loginGuard.clear(username);
        CommunityUser update = new CommunityUser();
        update.setId(user.getId());
        update.setLastLoginAt(LocalDateTime.now());
        communityUserService.updateById(update);
        return Result.ok(buildLoginResult(user));
    }

    /**
     * 社区端退出登录：将当前令牌加入黑名单，令牌立即失效。
     */
    @PostMapping("/logout")
    public Result<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            try {
                tokenBlacklistService.revoke(
                        jwtUtil.parse(authorization.substring("Bearer ".length()).trim()));
            } catch (Exception ignored) {
                // 已过期/非法令牌无需吊销
            }
        }
        return Result.ok();
    }

    /**
     * 当前登录的社区工作人员信息。
     */
    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        CommunityUser user = communityUserService.getById(UserContext.getUserId());
        if (user == null) {
            return Result.fail("账号不存在");
        }
        return Result.ok(profile(user));
    }

    /**
     * 修改密码：校验原密码，新密码需至少 8 位且同时包含字母与数字。
     */
    @PostMapping("/password")
    public Result<Void> changePassword(@Valid @RequestBody CommunityAuthChangePasswordRequest body) {
        CommunityUser user = communityUserService.getById(UserContext.getUserId());
        if (user == null) {
            return Result.fail("账号不存在");
        }
        String oldPassword = body.oldPassword() == null ? "" : body.oldPassword();
        String newPassword = body.newPassword() == null ? "" : body.newPassword();
        if (!passwordEncoder.matches(oldPassword, user.getPassword())) {
            return Result.fail("原密码不正确");
        }
        if (newPassword.length() < 8
                || !newPassword.matches(".*[A-Za-z].*") || !newPassword.matches(".*\\d.*")) {
            return Result.fail("新密码至少 8 位，且需同时包含字母和数字");
        }
        if (passwordEncoder.matches(newPassword, user.getPassword())) {
            return Result.fail("新密码不能与原密码相同");
        }
        user.setPassword(passwordEncoder.encode(newPassword));
        user.setUpdatedAt(LocalDateTime.now());
        communityUserService.updateById(user);
        // 改密后旧令牌全部失效（设计文档 §4.7：版本号递增）
        tokenVersionProvider.bump(UserContext.ROLE_COMMUNITY, user.getId());
        auditLogService.record("community.password.change", "community_user", user.getId(),
                "修改登录密码", null);
        return Result.ok();
    }

    private Map<String, Object> buildLoginResult(CommunityUser user) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", jwtUtil.generateCommunity(user.getId(), user.getUsername()));
        // 兼容期双写：开关打开时同时下发新格式令牌（app.token.dual-write）
        loginTokenAssembler.append(data, UserContext.ROLE_COMMUNITY, user.getId(), user.getUsername());
        data.put("user", profile(user));
        return data;
    }

    private Map<String, Object> profile(CommunityUser user) {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", user.getId());
        profile.put("username", user.getUsername());
        profile.put("realName", user.getRealName());
        profile.put("role", user.getRole());
        profile.put("roleLabel", roleLabel(user.getRole()));
        profile.put("community", user.getCommunity());
        profile.put("phone", user.getPhone());
        return profile;
    }

    private String roleLabel(String role) {
        if ("doctor".equals(role)) {
            return "社区医生";
        }
        if ("admin".equals(role)) {
            return "社区管理员";
        }
        return "网格员";
    }
}
