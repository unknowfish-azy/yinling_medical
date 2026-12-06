package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CaregiverAuthorization;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.DataAccessLog;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.FamilyElder;
import com.example.ylysh.mapper.CaregiverAuthorizationMapper;
import com.example.ylysh.mapper.DataAccessLogMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 数据域授权边界：家属读写、显式授权过期、社区同社区与医生角色、照片单独授权、老人本人。
 */
@ExtendWith(MockitoExtension.class)
class AuthorizationServiceTest {

    @Mock
    private CaregiverAuthorizationMapper authorizationMapper;
    @Mock
    private DataAccessLogMapper accessLogMapper;
    @Mock
    private FamilyElderService familyElderService;
    @Mock
    private CommunityUserService communityUserService;
    @Mock
    private ElderService elderService;

    @InjectMocks
    private AuthorizationService service;

    @Test
    @DisplayName("绑定生效的家属默认可读用药数据")
    void boundFamilyCanReadByDefault() {
        when(familyElderService.bindingOf(1L, 2L)).thenReturn(binding(FamilyElder.ROLE_MEMBER));
        when(authorizationMapper.selectList(any(Wrapper.class))).thenReturn(List.of());

        assertTrue(service.canAccess(1L, UserContext.ROLE_FAMILY, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_READ));
    }

    @Test
    @DisplayName("只读成员不能写用药数据")
    void viewerCannotWrite() {
        when(familyElderService.bindingOf(1L, 2L)).thenReturn(binding(FamilyElder.ROLE_VIEWER));
        when(authorizationMapper.selectList(any(Wrapper.class))).thenReturn(List.of());

        assertFalse(service.canAccess(1L, UserContext.ROLE_FAMILY, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_WRITE));
    }

    @Test
    @DisplayName("显式授权过期后拒绝，即使角色默认可读")
    void expiredGrantIsRejected() {
        when(familyElderService.bindingOf(1L, 2L)).thenReturn(binding(FamilyElder.ROLE_PRIMARY));
        when(authorizationMapper.selectList(any(Wrapper.class)))
                .thenReturn(List.of(grant(CaregiverAuthorization.DOMAIN_MEDICATION,
                        CaregiverAuthorization.ACTION_READ,
                        LocalDateTime.now().minusDays(2), LocalDateTime.now().minusDays(1))));

        assertFalse(service.canAccess(1L, UserContext.ROLE_FAMILY, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_READ));
    }

    @Test
    @DisplayName("有效期内的显式授权放行")
    void validGrantIsAllowed() {
        when(familyElderService.bindingOf(1L, 2L)).thenReturn(binding(FamilyElder.ROLE_VIEWER));
        when(authorizationMapper.selectList(any(Wrapper.class)))
                .thenReturn(List.of(grant(CaregiverAuthorization.DOMAIN_PHOTO,
                        CaregiverAuthorization.ACTION_READ,
                        LocalDateTime.now().minusHours(1), LocalDateTime.now().plusDays(1))));

        assertTrue(service.canAccess(1L, UserContext.ROLE_FAMILY, 2L,
                CaregiverAuthorization.DOMAIN_PHOTO, CaregiverAuthorization.ACTION_READ));
    }

    @Test
    @DisplayName("社区医生同社区可读医疗数据，非医生拒绝")
    void communityDoctorCanReadMedicalData() {
        when(communityUserService.getById(11L)).thenReturn(communityUser("doctor"));
        when(elderService.getById(2L)).thenReturn(elder());
        when(authorizationMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        assertTrue(service.canAccess(11L, UserContext.ROLE_COMMUNITY, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_READ));

        when(communityUserService.getById(11L)).thenReturn(communityUser("grid"));
        assertFalse(service.canAccess(11L, UserContext.ROLE_COMMUNITY, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_READ));
    }

    @Test
    @DisplayName("社区跨社区一律拒绝")
    void communityOutsideScopeIsRejected() {
        CommunityUser user = communityUser("doctor");
        user.setCommunity("其他社区");
        when(communityUserService.getById(11L)).thenReturn(user);
        when(elderService.getById(2L)).thenReturn(elder());

        assertFalse(service.canAccess(11L, UserContext.ROLE_COMMUNITY, 2L,
                CaregiverAuthorization.DOMAIN_RISK, CaregiverAuthorization.ACTION_READ));
    }

    @Test
    @DisplayName("社区查看照片必须有显式授权")
    void communityPhotoNeedsExplicitGrant() {
        when(communityUserService.getById(11L)).thenReturn(communityUser("doctor"));
        when(elderService.getById(2L)).thenReturn(elder());
        when(authorizationMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        assertFalse(service.canAccess(11L, UserContext.ROLE_COMMUNITY, 2L,
                CaregiverAuthorization.DOMAIN_PHOTO, CaregiverAuthorization.ACTION_READ));

        when(authorizationMapper.selectList(any(Wrapper.class)))
                .thenReturn(List.of(grant(CaregiverAuthorization.DOMAIN_PHOTO,
                        CaregiverAuthorization.ACTION_READ,
                        LocalDateTime.now().minusHours(1), LocalDateTime.now().plusHours(2))));
        assertTrue(service.canAccess(11L, UserContext.ROLE_COMMUNITY, 2L,
                CaregiverAuthorization.DOMAIN_PHOTO, CaregiverAuthorization.ACTION_READ));
    }

    @Test
    @DisplayName("老人只能访问自己的数据")
    void elderOnlyOwnData() {
        assertTrue(service.canAccess(2L, UserContext.ROLE_ELDER, 2L,
                CaregiverAuthorization.DOMAIN_RECORD, CaregiverAuthorization.ACTION_READ));
        assertFalse(service.canAccess(3L, UserContext.ROLE_ELDER, 2L,
                CaregiverAuthorization.DOMAIN_RECORD, CaregiverAuthorization.ACTION_READ));
    }

    @Test
    @DisplayName("授权判断同时写入访问审计")
    void accessDecisionIsAudited() {
        when(familyElderService.bindingOf(1L, 2L)).thenReturn(binding(FamilyElder.ROLE_MEMBER));
        when(authorizationMapper.selectList(any(Wrapper.class))).thenReturn(List.of());

        service.canAccessAndAudit(1L, UserContext.ROLE_FAMILY, 2L,
                CaregiverAuthorization.DOMAIN_RECORD, CaregiverAuthorization.ACTION_READ,
                "voice_record", "10");

        // OPT-05：审计改为缓冲写入，flush 时批量落库；此处触发 flush 验证不丢审计
        service.flushAuditBuffer();
        verify(accessLogMapper).insertBatch(any(java.util.List.class));
    }

    @Test
    @DisplayName("OPT-04 批量授权过滤与逐条判定一致：绑定生效放行")
    void filterAllowedEldersKeepsBoundFamily() {
        FamilyElder binding = binding(FamilyElder.ROLE_MEMBER);
        when(familyElderService.list(any(Wrapper.class))).thenReturn(List.of(binding));
        when(authorizationMapper.selectList(any(Wrapper.class))).thenReturn(List.of());

        List<Long> allowed = service.filterAllowedElders(1L, UserContext.ROLE_FAMILY,
                List.of(2L, 3L), CaregiverAuthorization.DOMAIN_RECORD,
                CaregiverAuthorization.ACTION_READ);

        org.junit.jupiter.api.Assertions.assertEquals(List.of(2L), allowed);
    }

    @Test
    @DisplayName("OPT-04 显式授权过期时批量过滤同样拒绝")
    void filterAllowedEldersRejectsExpiredGrant() {
        when(familyElderService.list(any(Wrapper.class)))
                .thenReturn(List.of(binding(FamilyElder.ROLE_PRIMARY)));
        when(authorizationMapper.selectList(any(Wrapper.class)))
                .thenReturn(List.of(grant(CaregiverAuthorization.DOMAIN_MEDICATION,
                        CaregiverAuthorization.ACTION_READ,
                        LocalDateTime.now().minusDays(2), LocalDateTime.now().minusDays(1))));

        List<Long> allowed = service.filterAllowedElders(1L, UserContext.ROLE_FAMILY,
                List.of(2L), CaregiverAuthorization.DOMAIN_MEDICATION,
                CaregiverAuthorization.ACTION_READ);

        assertTrue(allowed.isEmpty());
    }

    private FamilyElder binding(String role) {
        FamilyElder binding = new FamilyElder();
        binding.setUserId(1L);
        binding.setElderId(2L);
        binding.setRole(role);
        binding.setStatus(FamilyElder.STATUS_ACTIVE);
        return binding;
    }

    private CaregiverAuthorization grant(String domain, String action,
                                         LocalDateTime from, LocalDateTime until) {
        CaregiverAuthorization grant = new CaregiverAuthorization();
        grant.setGranteeType(CaregiverAuthorization.TYPE_FAMILY);
        grant.setGranteeId(1L);
        grant.setElderId(2L);
        grant.setDataDomain(domain);
        grant.setAction(action);
        grant.setValidFrom(from);
        grant.setValidUntil(until);
        grant.setStatus(CaregiverAuthorization.STATUS_ACTIVE);
        return grant;
    }

    private CommunityUser communityUser(String role) {
        CommunityUser user = new CommunityUser();
        user.setId(11L);
        user.setCommunity("幸福社区");
        user.setRole(role);
        return user;
    }

    private Elder elder() {
        Elder elder = new Elder();
        elder.setId(2L);
        elder.setCommunity("幸福社区");
        return elder;
    }
}