package com.example.ylysh.controller;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.service.DrugInteractionService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.MedicationStockService;
import com.example.ylysh.service.NotificationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MedicationPlanControllerTest {

    @Mock
    private MedicationPlanService medicationPlanService;
    @Mock
    private FamilyElderService familyElderService;
    @Mock
    private DrugInteractionService drugInteractionService;
    @Mock
    private MedicationStockService medicationStockService;
    @Mock
    private NotificationService notificationService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        MedicationPlanController controller = new MedicationPlanController(
                medicationPlanService, familyElderService, drugInteractionService,
                medicationStockService, notificationService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        UserContext.setUserId(9L);
        UserContext.setRole(UserContext.ROLE_FAMILY);
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));
        when(familyElderService.canWrite(9L, 1L)).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void duplicateReturnsExistingPlanWithoutNotification() throws Exception {
        MedicationPlan existing = plan(88L);
        when(medicationPlanService.createIfAbsent(any()))
                .thenReturn(new MedicationPlanService.CreateResult(false, existing));

        mockMvc.perform(post("/api/medication-plan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"medicineName\":\"二甲双胍\",\"remindTime\":\"08:00:00\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.id").value(88))
                .andExpect(jsonPath("$.data.created").value(false))
                .andExpect(jsonPath("$.data.duplicate").value(true));

        verify(notificationService, never()).notifyElderFamily(any(), any(), any(), any(), any());
    }

    @Test
    void createdPlanNotifiesFamily() throws Exception {
        MedicationPlan created = plan(101L);
        when(medicationPlanService.createIfAbsent(any()))
                .thenReturn(new MedicationPlanService.CreateResult(true, created));

        mockMvc.perform(post("/api/medication-plan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"medicineName\":\"二甲双胍\",\"remindTime\":\"08:00:00\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(101))
                .andExpect(jsonPath("$.data.created").value(true))
                .andExpect(jsonPath("$.data.duplicate").value(false));

        verify(notificationService).notifyElderFamily(any(), any(), any(), any(), any());
    }

    private MedicationPlan plan(Long id) {
        MedicationPlan plan = new MedicationPlan();
        plan.setId(id);
        plan.setElderId(1L);
        plan.setMedicineName("二甲双胍");
        plan.setStatus(MedicationPlan.STATUS_ENABLED);
        return plan;
    }
}