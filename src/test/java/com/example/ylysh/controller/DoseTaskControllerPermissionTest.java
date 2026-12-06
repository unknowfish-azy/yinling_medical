package com.example.ylysh.controller;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CaregiverAuthorization;
import com.example.ylysh.service.AuthorizationService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.MedicationPlanService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 人工补记的权限边界：{@code markManual} 只按 dose_task.id 条件更新，
 * 归属校验必须在控制器里做，否则 id 可遍历、能改别人老人的剂次。
 */
@ExtendWith(MockitoExtension.class)
class DoseTaskControllerPermissionTest {

    @Mock
    private DoseTaskService doseTaskService;
    @Mock
    private MedicationPlanService medicationPlanService;
    @Mock
    private AuthorizationService authorizationService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        DoseTaskController controller =
                new DoseTaskController(doseTaskService, medicationPlanService, authorizationService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        UserContext.setUserId(9L);
        UserContext.setRole(UserContext.ROLE_FAMILY);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void rejectsTaskOfElderBoundToAnotherFamily() throws Exception {
        when(doseTaskService.elderIdOf(500L)).thenReturn(2L);
        when(authorizationService.canAccessAndAudit(9L, UserContext.ROLE_FAMILY, 2L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_WRITE,
                "dose_task", "500")).thenReturn(false);

        mockMvc.perform(post("/api/dose-task/500/mark").param("status", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));

        verify(doseTaskService, never()).markManual(anyLong(), anyInt());
    }

    @Test
    void rejectsReadOnlyMember() throws Exception {
        when(doseTaskService.elderIdOf(501L)).thenReturn(1L);
        when(authorizationService.canAccessAndAudit(9L, UserContext.ROLE_FAMILY, 1L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_WRITE,
                "dose_task", "501")).thenReturn(false);

        mockMvc.perform(post("/api/dose-task/501/mark").param("status", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));

        verify(doseTaskService, never()).markManual(anyLong(), anyInt());
    }

    @Test
    void rejectsUnknownTask() throws Exception {
        when(doseTaskService.elderIdOf(502L)).thenReturn(null);

        mockMvc.perform(post("/api/dose-task/502/mark").param("status", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));

        verify(doseTaskService, never()).markManual(anyLong(), anyInt());
    }

    @Test
    void marksTaskOfWritableBoundElder() throws Exception {
        when(doseTaskService.elderIdOf(503L)).thenReturn(1L);
        when(authorizationService.canAccessAndAudit(9L, UserContext.ROLE_FAMILY, 1L,
                CaregiverAuthorization.DOMAIN_MEDICATION, CaregiverAuthorization.ACTION_WRITE,
                "dose_task", "503")).thenReturn(true);
        when(doseTaskService.markManual(503L, 1)).thenReturn(true);

        mockMvc.perform(post("/api/dose-task/503/mark").param("status", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value(1));

        verify(doseTaskService).markManual(503L, 1);
    }
}
