package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.config.JwtUtil;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.service.CommunityUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /**
     * 社区账号登录。
     */
    @PostMapping("/login")
    public Result<Map<String, Object>> login(@RequestBody Map<String, String> body) {
        String username = body.getOrDefault("username", "").trim();
        String password = body.getOrDefault("password", "");
        if (username.isEmpty() || password.isEmpty()) {
            return Result.fail("请输入账号和密码");
        }
        CommunityUser user = communityUserService.findByUsername(username);
        if (user == null || !passwordEncoder.matches(password, user.getPassword())) {
            return Result.fail("账号或密码错误");
        }
        if (Integer.valueOf(0).equals(user.getStatus())) {
            return Result.fail("该账号已停用，请联系社区管理员");
        }
        return Result.ok(buildLoginResult(user));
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

    private Map<String, Object> buildLoginResult(CommunityUser user) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", jwtUtil.generateCommunity(user.getId(), user.getUsername()));
        data.put("user", profile(user));
        return data;
    }

    private Map<String, Object> profile(CommunityUser user) {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", user.getId());
        profile.put("username", user.getUsername());
        profile.put("realName", user.getRealName());
        profile.put("role", user.getRole());
        profile.put("roleLabel", "doctor".equals(user.getRole()) ? "社区医生" : "网格员");
        profile.put("community", user.getCommunity());
        profile.put("phone", user.getPhone());
        return profile;
    }
}
