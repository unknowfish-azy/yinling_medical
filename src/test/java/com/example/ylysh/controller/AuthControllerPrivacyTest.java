package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.config.JwtUtil;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.TokenBlacklistService;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.dto.request.AuthConsentPrivacyRequest;
import com.example.ylysh.dto.request.AuthLoginRequest;
import com.example.ylysh.dto.request.AuthRegisterRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 隐私协议同意链路：注册/登录不视为同意，只有显式调用同意接口才落库。
 */
class AuthControllerPrivacyTest {

    private final FamilyUserService familyUserService = mock(FamilyUserService.class);
    private final FamilyElderService familyElderService = mock(FamilyElderService.class);
    private final ElderService elderService = mock(ElderService.class);
    private final JwtUtil jwtUtil = mock(JwtUtil.class);
    private final RateLimitService rateLimitService = mock(RateLimitService.class);
    private final TokenBlacklistService tokenBlacklistService = mock(TokenBlacklistService.class);

    private final AuthController controller = new AuthController(
            familyUserService, familyElderService, elderService, jwtUtil, rateLimitService,
            tokenBlacklistService, mock(com.example.ylysh.security.token.LoginTokenAssembler.class));

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void registerDoesNotMarkConsentByDefault() {
        when(familyUserService.findByUsername("newuser")).thenReturn(null);
        doAnswer(invocation -> {
            FamilyUser saved = invocation.getArgument(0);
            saved.setId(11L);
            return true;
        }).when(familyUserService).save(any(FamilyUser.class));
        when(jwtUtil.generateFamily(11L, "newuser")).thenReturn("token");
        when(familyElderService.eldersOf(anyLong())).thenReturn(List.of());

        Result<Map<String, Object>> result = controller.register(
                new AuthRegisterRequest("newuser", "123456", "新用户", null));

        assertEquals(0, result.getCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> user = (Map<String, Object>) result.getData().get("user");
        assertEquals(Boolean.FALSE, user.get("privacyConsented"));
    }

    @Test
    void consentPersistsTimestampAndVersion() {
        FamilyUser user = new FamilyUser();
        user.setId(7L);
        user.setUsername("family");
        UserContext.setUserId(7L);
        when(familyUserService.getById(7L)).thenReturn(user);

        Result<Map<String, Object>> result = controller.consentPrivacy(new AuthConsentPrivacyRequest("2026-12-06"));

        assertEquals(0, result.getCode());
        assertNotNull(user.getPrivacyConsentAt());
        assertEquals("2026-12-06", user.getPrivacyVersion());
        assertEquals(Boolean.TRUE, result.getData().get("privacyConsented"));
        verify(familyUserService).updateById(user);
    }

    @Test
    void consentWithoutBodyFallsBackToCurrentVersion() {
        FamilyUser user = new FamilyUser();
        user.setId(8L);
        UserContext.setUserId(8L);
        when(familyUserService.getById(8L)).thenReturn(user);

        Result<Map<String, Object>> result = controller.consentPrivacy(null);

        assertEquals(0, result.getCode());
        assertEquals(AuthController.PRIVACY_VERSION, user.getPrivacyVersion());
    }

    @Test
    void loginReturnsConsentFlagAfterAgreement() {
        FamilyUser user = new FamilyUser();
        user.setId(9L);
        user.setUsername("family");
        user.setPassword(new BCryptPasswordEncoder().encode("123456"));
        user.setPrivacyConsentAt(LocalDateTime.now());
        user.setPrivacyVersion(AuthController.PRIVACY_VERSION);

        when(rateLimitService.tryAcquire(anyString(), anyInt(), anyLong())).thenReturn(true);
        when(familyUserService.findByUsername("family")).thenReturn(user);
        when(jwtUtil.generateFamily(9L, "family")).thenReturn("token");
        when(familyElderService.eldersOf(9L)).thenReturn(List.of());

        Result<Map<String, Object>> result = controller.login(
                new AuthLoginRequest("family", "123456"), new org.springframework.mock.web.MockHttpServletRequest());

        assertEquals(0, result.getCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> profile = (Map<String, Object>) result.getData().get("user");
        assertEquals(Boolean.TRUE, profile.get("privacyConsented"));
        assertEquals(AuthController.PRIVACY_VERSION, profile.get("privacyVersion"));
    }

    @Test
    void meKeepsConsentFlagForExistingUser() {
        FamilyUser user = new FamilyUser();
        user.setId(10L);
        user.setUsername("family");
        UserContext.setUserId(10L);
        when(familyUserService.getById(10L)).thenReturn(user);
        when(jwtUtil.generateFamily(10L, "family")).thenReturn("token");
        when(familyElderService.eldersOf(10L)).thenReturn(List.of());

        Result<Map<String, Object>> result = controller.me();

        @SuppressWarnings("unchecked")
        Map<String, Object> profile = (Map<String, Object>) result.getData().get("user");
        assertFalse((Boolean) profile.get("privacyConsented"));
    }
}