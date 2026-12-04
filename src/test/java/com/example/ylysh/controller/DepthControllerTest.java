package com.example.ylysh.controller;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.DepthService;
import com.example.ylysh.service.FamilyElderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 决策深度接口：只验证路由、数据范围与越权拦截，不重复测算法本身（算法另有单测）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DepthControllerTest {

    private static final Long FAMILY_USER_ID = 7L;

    @Mock
    private DepthService depthService;
    @Mock
    private FamilyElderService familyElderService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        UserContext.setUserId(FAMILY_USER_ID);
        UserContext.setRole(UserContext.ROLE_FAMILY);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new DepthController(depthService, familyElderService))
                .build();
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void uncertaintyShouldUseBoundElderScope() throws Exception {
        when(familyElderService.elderIdsOf(FAMILY_USER_ID)).thenReturn(List.of(1L));
        when(depthService.uncertainty(List.of(1L)))
                .thenReturn(Map.of("available", true, "abstained", 1));

        mockMvc.perform(get("/api/depth/uncertainty"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.available").value(true));

        verify(depthService).uncertainty(List.of(1L));
    }

    @Test
    void causalShouldForwardWindowDays() throws Exception {
        when(familyElderService.elderIdsOf(FAMILY_USER_ID)).thenReturn(List.of(1L));
        when(depthService.causal(List.of(1L), 14, null, null))
                .thenReturn(Map.of("available", true, "verdict", "moderate"));

        mockMvc.perform(get("/api/depth/causal").param("windowDays", "14"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.verdict").value("moderate"));

        verify(depthService).causal(List.of(1L), 14, null, null);
    }

    @Test
    void knowledgeShouldRejectElderOutsideScope() throws Exception {
        when(familyElderService.elderIdsOf(FAMILY_USER_ID)).thenReturn(List.of(1L));

        mockMvc.perform(get("/api/depth/knowledge").param("elderId", "99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));

        verify(depthService, never()).knowledge(anyLong());
    }

    @Test
    void knowledgeShouldPassForBoundElder() throws Exception {
        when(familyElderService.elderIdsOf(FAMILY_USER_ID)).thenReturn(List.of(1L));
        when(depthService.knowledge(1L))
                .thenReturn(Map.of("available", true, "riskLevel", "high"));

        mockMvc.perform(get("/api/depth/knowledge").param("elderId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.riskLevel").value("high"));
    }
}
