package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CaregiverAuthorization;
import com.example.ylysh.entity.MedicationEvent;
import com.example.ylysh.service.AuthorizationService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.MedicationEventService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 用药事实只读接口：绑定校验、管理员放行、剂次不存在。
 */
@ExtendWith(MockitoExtension.class)
class MedicationEventControllerTest {

    @Mock
    private MedicationEventService eventService;

    @Mock
    private DoseTaskService doseTaskService;

    @Mock
    private AuthorizationService authorizationService;

    private MedicationEventController controller;

    @BeforeEach
    void setUp() {
        controller = new MedicationEventController(eventService, doseTaskService, authorizationService);
        UserContext.setUserId(1L);
        UserContext.setRole(UserContext.ROLE_FAMILY);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("已绑定家属可查看时间线")
    void boundFamilyCanReadTimeline() {
        when(authorizationService.canAccessAndAudit(1L, UserContext.ROLE_FAMILY, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_READ,
                "medication_event", null)).thenReturn(true);
        when(eventService.timeline(2L, null, null)).thenReturn(List.of());

        Result<List<MedicationEvent>> result = controller.timeline(2L, null, null);

        assertEquals(0, result.getCode());
    }

    @Test
    @DisplayName("未绑定家属不能查看时间线")
    void unboundFamilyCannotReadTimeline() {
        when(authorizationService.canAccessAndAudit(1L, UserContext.ROLE_FAMILY, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_READ,
                "medication_event", null)).thenReturn(false);

        Result<List<MedicationEvent>> result = controller.timeline(2L, null, null);

        assertEquals(1, result.getCode());
    }

    @Test
    @DisplayName("管理员可查看时间线")
    void adminCanReadTimeline() {
        UserContext.setRole(UserContext.ROLE_ADMIN);
        when(authorizationService.canAccessAndAudit(1L, UserContext.ROLE_ADMIN, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_READ,
                "medication_event", null)).thenReturn(true);
        when(eventService.timeline(2L, null, null)).thenReturn(List.of());

        Result<List<MedicationEvent>> result = controller.timeline(2L, null, null);

        assertEquals(0, result.getCode());
    }

    @Test
    @DisplayName("剂次不存在返回失败")
    void missingDoseReturnsFail() {
        when(doseTaskService.elderIdOf(10L)).thenReturn(null);

        Result<List<MedicationEvent>> result = controller.doseTimeline(10L);

        assertEquals(1, result.getCode());
    }

    @Test
    @DisplayName("剂次存在但未绑定返回失败")
    void unboundDoseReturnsFail() {
        when(doseTaskService.elderIdOf(10L)).thenReturn(2L);
        when(authorizationService.canAccessAndAudit(1L, UserContext.ROLE_FAMILY, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_READ,
                "medication_event", null)).thenReturn(false);

        Result<List<MedicationEvent>> result = controller.doseTimeline(10L);

        assertEquals(1, result.getCode());
    }

    @Test
    @DisplayName("确认状态接口返回 confirmed 与核验状态")
    void confirmationReturnsStatus() {
        when(doseTaskService.elderIdOf(10L)).thenReturn(2L);
        when(authorizationService.canAccessAndAudit(1L, UserContext.ROLE_FAMILY, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_READ,
                "medication_event", null)).thenReturn(true);
        when(eventService.confirmedTaken(10L)).thenReturn(false);
        when(eventService.latestVerificationStatus(10L)).thenReturn(MedicationEvent.VERIFICATION_UNVERIFIED);

        Result<Map<String, Object>> result = controller.confirmation(10L);

        assertEquals(0, result.getCode());
        assertFalse((Boolean) result.getData().get("confirmed"));
        assertEquals(MedicationEvent.VERIFICATION_UNVERIFIED, result.getData().get("verificationStatus"));
    }

    @Test
    @DisplayName("管理员可查看确认状态")
    void adminCanReadConfirmation() {
        UserContext.setRole(UserContext.ROLE_ADMIN);
        when(doseTaskService.elderIdOf(10L)).thenReturn(2L);
        when(authorizationService.canAccessAndAudit(1L, UserContext.ROLE_ADMIN, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_READ,
                "medication_event", null)).thenReturn(true);
        when(eventService.confirmedTaken(10L)).thenReturn(true);
        when(eventService.latestVerificationStatus(10L)).thenReturn(MedicationEvent.VERIFICATION_VERIFIED);

        Result<Map<String, Object>> result = controller.confirmation(10L);

        assertEquals(0, result.getCode());
        assertTrue((Boolean) result.getData().get("confirmed"));
    }
}