package com.example.ylysh.security.token;

import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 令牌版本号实现用例：缓存命中、缓存关闭、自增后立即失效。
 */
class CachedTokenVersionProviderTest {

    private FamilyUserService familyUserService;
    private ElderService elderService;
    private CommunityUserService communityUserService;
    private AdminUserService adminUserService;
    private TokenProperties properties;
    private CachedTokenVersionProvider provider;

    @BeforeEach
    void setUp() {
        familyUserService = mock(FamilyUserService.class);
        elderService = mock(ElderService.class);
        communityUserService = mock(CommunityUserService.class);
        adminUserService = mock(AdminUserService.class);
        properties = new TokenProperties();
        provider = new CachedTokenVersionProvider(
                familyUserService, elderService, communityUserService, adminUserService, properties);
    }

    @Test
    @DisplayName("缓存期内只查一次账号表")
    void currentVersion_cachedWithinTtl() {
        when(familyUserService.getById(7L)).thenReturn(user(7L, 3));

        assertThat(provider.currentVersion("family", 7L)).isEqualTo(3);
        assertThat(provider.currentVersion("family", 7L)).isEqualTo(3);
        verify(familyUserService, times(1)).getById(7L);
    }

    @Test
    @DisplayName("缓存 TTL 设为 0 时每次都查库")
    void currentVersion_cacheDisabled_queriesEveryTime() {
        properties.setVerCacheTtlSeconds(0);
        when(familyUserService.getById(7L)).thenReturn(user(7L, 1));

        provider.currentVersion("family", 7L);
        provider.currentVersion("family", 7L);
        verify(familyUserService, times(2)).getById(7L);
    }

    @Test
    @DisplayName("账号不存在时按版本号 0 处理，避免伪造令牌打穿数据库")
    void currentVersion_unknownAccount_returnsZero() {
        when(familyUserService.getById(99L)).thenReturn(null);

        assertThat(provider.currentVersion("family", 99L)).isZero();
    }

    @Test
    @DisplayName("service 受众无账号表，版本号恒为 0")
    void currentVersion_serviceAudience_returnsZero() {
        assertThat(provider.currentVersion("service", 1L)).isZero();
        verify(familyUserService, never()).getById(anyLong());
    }

    @Test
    @DisplayName("自增版本号写回账号表，并使缓存立即失效")
    void bump_incrementsAndInvalidatesCache() {
        FamilyUser user = user(7L, 1);
        when(familyUserService.getById(7L)).thenReturn(user);
        assertThat(provider.currentVersion("family", 7L)).isEqualTo(1);

        assertThat(provider.bump("family", 7L)).isEqualTo(2);
        ArgumentCaptor<FamilyUser> captor = ArgumentCaptor.forClass(FamilyUser.class);
        verify(familyUserService).updateById(captor.capture());
        assertThat(captor.getValue().getTokenVersion()).isEqualTo(2);

        // 缓存已失效：再次读取拿到库中的新版本号（首次读、自增读、失效后重读共 3 次）
        assertThat(provider.currentVersion("family", 7L)).isEqualTo(2);
        verify(familyUserService, times(3)).getById(7L);
    }

    @Test
    @DisplayName("受众未知或主体为 0 时不自增")
    void bump_unsupportedAudience_returnsZero() {
        assertThat(provider.bump("service", 1L)).isZero();
        assertThat(provider.bump("family", 0L)).isZero();
        verify(familyUserService, never()).updateById(org.mockito.ArgumentMatchers.any(FamilyUser.class));
    }

    private FamilyUser user(Long id, int version) {
        FamilyUser user = new FamilyUser();
        user.setId(id);
        user.setTokenVersion(version);
        return user;
    }
}
