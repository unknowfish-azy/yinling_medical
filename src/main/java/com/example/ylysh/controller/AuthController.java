package com.example.ylysh.controller;

import com.example.ylysh.common.ClientIpUtils;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.config.JwtUtil;
import com.example.ylysh.dto.request.AuthConsentPrivacyRequest;
import com.example.ylysh.dto.request.AuthElderLoginRequest;
import com.example.ylysh.dto.request.AuthElderRegisterRequest;
import com.example.ylysh.dto.request.AuthLoginRequest;
import com.example.ylysh.dto.request.AuthRegisterRequest;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.security.token.LoginTokenAssembler;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 家属端账号：注册、登录、当前登录信息。
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    /** 当前隐私协议版本；前端展示与同意记录必须使用同一版本号 */
    public static final String PRIVACY_VERSION = "2026-12-06";

    private final FamilyUserService familyUserService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final JwtUtil jwtUtil;
    private final RateLimitService rateLimitService;
    private final TokenBlacklistService tokenBlacklistService;
    private final LoginTokenAssembler loginTokenAssembler;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /**
     * 登录：账号 + 密码，成功返回 token 与绑定的老人列表。
     */
    @PostMapping("/login")
    public Result<Map<String, Object>> login(@Valid @RequestBody AuthLoginRequest body,
                                             HttpServletRequest request) {
        String username = body.username() == null ? "" : body.username().trim();
        String password = body.password() == null ? "" : body.password();
        if (username.isEmpty() || password.isEmpty()) {
            return Result.fail("请输入账号和密码");
        }
        // 同一账号 5 分钟内最多尝试 10 次，避免脚本暴力猜测密码
        if (!rateLimitService.tryAcquire("login:" + username.toLowerCase(), 10, 5 * 60 * 1000L)) {
            return Result.fail("登录尝试过于频繁，请 5 分钟后再试");
        }
        // 同一来源 IP 5 分钟内最多尝试 20 次，防分布式撞库
        String ip = ClientIpUtils.resolve(request);
        if (!rateLimitService.tryAcquire("login:ip:" + ip, 20, 5 * 60 * 1000L)) {
            return Result.fail("当前网络登录尝试过于频繁，请稍后再试");
        }

        FamilyUser user = familyUserService.findByUsername(username);
        if (user == null || !passwordEncoder.matches(password, user.getPassword())) {
            return Result.fail("账号或密码错误");
        }
        return Result.ok(buildLoginResult(user));
    }

    /**
     * 家属端退出登录：将当前令牌加入黑名单，令牌立即失效。
     */
    @PostMapping("/logout")
    public Result<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        revokeToken(authorization);
        return Result.ok();
    }

    /**
     * 注册：注册成功即返回 token，并可按需绑定老人。
     */
    @PostMapping("/register")
    public Result<Map<String, Object>> register(@Valid @RequestBody AuthRegisterRequest body) {
        String username = body.username() == null ? "" : body.username().trim();
        String password = body.password() == null ? "" : body.password();
        String nickname = body.nickname() == null ? "" : body.nickname().trim();

        if (username.length() < 3) {
            return Result.fail("账号至少 3 个字符");
        }
        if (password.length() < 6) {
            return Result.fail("密码至少 6 位");
        }
        if (familyUserService.findByUsername(username) != null) {
            return Result.fail("该账号已被注册");
        }

        FamilyUser user = new FamilyUser();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(password));
        user.setNickname(nickname.isEmpty() ? username : nickname);
        familyUserService.save(user);

        // 注册时可选填绑定码：仅凭码申请，不再接受直接传 elderIds 绑定
        if (body.bindCode() != null && !body.bindCode().isBlank()) {
            familyElderService.bindByCode(user.getId(), body.bindCode().trim(), "家属");
        }
        return Result.ok(buildLoginResult(user));
    }

    /**
     * 记录用户对隐私协议的同意。
     * <p>
     * 只有显式点击"同意"才会调用；注册与登录本身不构成同意。
     */
    @PostMapping("/privacy-consent")
    public Result<Map<String, Object>> consentPrivacy(@RequestBody(required = false) @Valid AuthConsentPrivacyRequest body) {
        FamilyUser user = familyUserService.getById(UserContext.getUserId());
        if (user == null) {
            return Result.fail("账号不存在");
        }
        String version = body == null ? "" : stringValue(body.version()).trim();
        user.setPrivacyConsentAt(LocalDateTime.now());
        user.setPrivacyVersion(version.isEmpty() ? PRIVACY_VERSION : version);
        familyUserService.updateById(user);
        return Result.ok(profileOf(user));
    }

    /**
     * 当前登录的家属信息与绑定的老人。
     */
    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        FamilyUser user = familyUserService.getById(UserContext.getUserId());
        if (user == null) {
            return Result.fail("账号不存在");
        }
        return Result.ok(buildLoginResult(user));
    }

    /**
     * 老人端登录：账号 + 密码，成功返回老人端 token 与老人信息。
     */
    @PostMapping("/elder/login")
    public Result<Map<String, Object>> elderLogin(@Valid @RequestBody AuthElderLoginRequest body,
                                                  HttpServletRequest request) {
        String username = body.username() == null ? "" : body.username().trim();
        String password = body.password() == null ? "" : body.password();
        if (username.isEmpty() || password.isEmpty()) {
            return Result.fail("请输入账号和密码");
        }
        String ip = ClientIpUtils.resolve(request);
        if (!rateLimitService.tryAcquire("elder:login:" + username.toLowerCase(), 10, 5 * 60 * 1000L)) {
            return Result.fail("登录尝试过于频繁，请 5 分钟后再试");
        }
        if (!rateLimitService.tryAcquire("elder:login:ip:" + ip, 20, 5 * 60 * 1000L)) {
            return Result.fail("当前网络登录尝试过于频繁，请稍后再试");
        }

        Elder elder = elderService.findByUsername(username);
        if (elder == null || elder.getPassword() == null
                || !passwordEncoder.matches(password, elder.getPassword())) {
            return Result.fail("账号或密码错误");
        }

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", elder.getId());
        profile.put("username", elder.getUsername());
        profile.put("name", elder.getName());
        profile.put("age", elder.getAge());
        profile.put("phone", elder.getPhone());

        return Result.ok(buildElderLoginData(elder));
    }

    /**
     * 老人端自助注册：账号 + 密码即可，姓名/手机号/社区可选。
     * 注册成功直接返回 token，减少老人额外操作。
     */
    @PostMapping("/elder/register")
    public Result<Map<String, Object>> elderRegister(@Valid @RequestBody AuthElderRegisterRequest body) {
        String username = body.username() == null ? "" : body.username().trim();
        String password = body.password() == null ? "" : body.password();
        if (!username.matches("^[A-Za-z0-9_]{3,32}$")) {
            return Result.fail("账号需 3-32 位，只能包含字母、数字和下划线");
        }
        if (password.length() < 6 || password.length() > 32) {
            return Result.fail("密码需 6-32 位");
        }
        if (elderService.findByUsername(username) != null) {
            return Result.fail("该账号已被注册，请换一个");
        }

        Elder elder = new Elder();
        elder.setUsername(username);
        elder.setPassword(passwordEncoder.encode(password));
        String name = body.name() == null ? "" : body.name().trim();
        elder.setName(name.isEmpty() ? "长者" + username : name);
        elder.setPhone(body.phone() == null ? null : body.phone().trim());
        String community = body.community() == null ? "" : body.community().trim();
        elder.setCommunity(community.isEmpty() ? "演示社区" : community);
        elder.setBindCode(generateBindCode());
        elder.setDeleted(0);
        elderService.save(elder);

        return Result.ok(buildElderLoginData(elder));
    }

    /**
     * 老人端演示入口直登：按 1/2/3 映射到固定账号 elder4/5/6。
     * 账号由迁移预置、不过期、无需注册与验证，前端不接触明文密码。
     */
    @PostMapping("/elder/demo-login")
    public Result<Map<String, Object>> elderDemoLogin(@RequestBody Map<String, Object> body,
                                                      HttpServletRequest request) {
        String ip = ClientIpUtils.resolve(request);
        if (!rateLimitService.tryAcquire("elder:demo:" + ip, 60, 60 * 1000L)) {
            return Result.fail("操作过于频繁，请稍后再试");
        }
        int slot;
        try {
            slot = Integer.parseInt(String.valueOf(body.getOrDefault("slot", "")));
        } catch (NumberFormatException e) {
            return Result.fail("无效的演示入口");
        }
        if (slot < 1 || slot > 3) {
            return Result.fail("无效的演示入口");
        }
        Elder elder = elderService.findByUsername("elder" + (slot + 3));
        if (elder == null) {
            return Result.fail("演示账号尚未初始化，请联系管理员");
        }
        return Result.ok(buildElderLoginData(elder));
    }

    /** 老人端登录统一响应：token + 基础资料 */
    private Map<String, Object> buildElderLoginData(Elder elder) {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", elder.getId());
        profile.put("username", elder.getUsername());
        profile.put("name", elder.getName());
        profile.put("age", elder.getAge());
        profile.put("phone", elder.getPhone());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", jwtUtil.generateElder(elder.getId(), elder.getUsername()));
        // 兼容期双写：开关打开时同时下发新格式令牌（app.token.dual-write）
        loginTokenAssembler.append(data, UserContext.ROLE_ELDER, elder.getId(), elder.getUsername());
        data.put("user", profile);
        return data;
    }

    /** 生成唯一 6 位家属绑定码 */
    private String generateBindCode() {
        for (int i = 0; i < 20; i++) {
            String code = String.format("%06d", ThreadLocalRandom.current().nextInt(1000000));
            long exists = elderService.lambdaQuery().eq(Elder::getBindCode, code).count();
            if (exists == 0) {
                return code;
            }
        }
        return String.format("%06d", System.currentTimeMillis() % 1000000);
    }

    /**
     * 老人端退出登录：将当前令牌加入黑名单，令牌立即失效。
     */
    @PostMapping("/elder/logout")
    public Result<Void> elderLogout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        revokeToken(authorization);
        return Result.ok();
    }

    /** 吊销 Bearer 令牌；令牌已失效时忽略 */
    private void revokeToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return;
        }
        try {
            tokenBlacklistService.revoke(jwtUtil.parse(authorization.substring("Bearer ".length()).trim()));
        } catch (Exception ignored) {
            // 已过期/非法令牌无需吊销
        }
    }

    private Map<String, Object> buildLoginResult(FamilyUser user) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", jwtUtil.generateFamily(user.getId(), user.getUsername()));
        // 兼容期双写：开关打开时同时下发新格式令牌（app.token.dual-write）
        loginTokenAssembler.append(data, UserContext.ROLE_FAMILY, user.getId(), user.getUsername());

        data.put("user", profileOf(user));
        data.put("elders", familyElderService.eldersOf(user.getId()));
        return data;
    }

    private Map<String, Object> profileOf(FamilyUser user) {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", user.getId());
        profile.put("username", user.getUsername());
        profile.put("nickname", user.getNickname());
        profile.put("privacyConsented", user.getPrivacyConsentAt() != null);
        profile.put("privacyVersion", user.getPrivacyVersion());
        return profile;
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
