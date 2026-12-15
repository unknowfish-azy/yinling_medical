package com.example.ylysh.config;

import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.TokenBlacklistService;
import com.example.ylysh.security.vault.KeyVaultProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.handler.MappedInterceptor;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 放行清单回归：登录接口免鉴权，me 接口必须鉴权。
 * <p>
 * 这里直接复用 {@link WebMvcConfig#PUBLIC_API_PATHS} 装配拦截器，
 * 防止以后有人再把排除规则写成 {@code /api/auth/**} 这种目录前缀，
 * 把同目录下的 {@code /me} 一并放过。
 */
@ExtendWith(MockitoExtension.class)
class AuthPathExclusionTest {

    @Mock
    private JwtUtil jwtUtil;
    @Mock
    private CommunityUserService communityUserService;
    @Mock
    private AdminUserService adminUserService;
    @Mock
    private TokenBlacklistService tokenBlacklistService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        AuthInterceptor interceptor = new AuthInterceptor(
                jwtUtil, communityUserService, adminUserService, tokenBlacklistService,
                org.mockito.Mockito.mock(com.example.ylysh.security.token.TokenVerifier.class),
                new com.example.ylysh.security.token.TokenProperties(),
                org.mockito.Mockito.mock(KeyVaultProperties.class));
        MappedInterceptor mapped = new MappedInterceptor(
                new String[]{"/api/**"}, WebMvcConfig.PUBLIC_API_PATHS, interceptor);
        mockMvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .addInterceptors(mapped)
                .build();
    }

    @Test
    @DisplayName("登录接口不带 token 可以访问")
    void loginIsPublic() throws Exception {
        mockMvc.perform(post("/api/auth/login"))
                .andExpect(status().isOk())
                .andExpect(content().string("login"));
        mockMvc.perform(post("/api/community/auth/login"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/admin/auth/login"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("三个 me 接口不带 token 必须返回 401，不能静默放行")
    void meRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/community/auth/me"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/auth/me"))
                .andExpect(status().isUnauthorized());
    }

    /**
     * 场景：OCR 结构化接口未携带 token
     * 前置：拦截器按 /api/** 生效
     * 输入：POST /api/ocr/structured，无 Authorization
     * 预期：401，不能匿名调用付费 OCR
     */
    @Test
    @DisplayName("OCR 结构化接口不带 token 返回 401")
    void ocrStructuredRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/ocr/structured"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("放行清单只包含登录/注册动作，不包含 me")
    void publicPathsAreActionScoped() {
        for (String path : WebMvcConfig.PUBLIC_API_PATHS) {
            if (!path.startsWith("/api/events")) {
                // 令牌续期与登录/注册同属「换取令牌」动作，请求体自带刷新令牌，本身没有访问令牌
                boolean tokenExchange = "/api/auth/token/refresh".equals(path);
                org.junit.jupiter.api.Assertions.assertTrue(
                        path.endsWith("/login") || path.endsWith("/register")
                                || path.endsWith("/demo-login") || tokenExchange,
                        "非事件流的放行路径必须是具体动作：" + path);
            }
        }
    }

    /** 只用于验证拦截器是否命中，不承载业务逻辑 */
    @RestController
    static class ProbeController {

        @PostMapping("/api/auth/login")
        String login() {
            return "login";
        }

        @GetMapping("/api/auth/me")
        String me() {
            return "me";
        }

        @PostMapping("/api/community/auth/login")
        String communityLogin() {
            return "login";
        }

        @GetMapping("/api/community/auth/me")
        String communityMe() {
            return "me";
        }

        @PostMapping("/api/admin/auth/login")
        String adminLogin() {
            return "login";
        }

        @GetMapping("/api/admin/auth/me")
        String adminMe() {
            return "me";
        }

        @PostMapping("/api/ocr/structured")
        String ocrStructured() {
            return "ocr";
        }
    }
}