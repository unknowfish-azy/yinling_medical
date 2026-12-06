package com.example.ylysh.controller;

import com.example.ylysh.common.UserContext;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.AuthorizationService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.VoiceRecordService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 用药记录列表测试：分页参数、大屏下钻的老人筛选与越权拦截。
 */
@ExtendWith(MockitoExtension.class)
class RecordControllerTest {

    @Mock
    private VoiceRecordService voiceRecordService;
    @Mock
    private MedicationPlanService medicationPlanService;
    @Mock
    private FamilyElderService familyElderService;
    @Mock
    private ElderService elderService;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private AuthorizationService authorizationService;

    private MockMvc mockMvc;

    private final Elder elder = new Elder();

    @BeforeEach
    void setUp() {
        RecordController controller = new RecordController(
                voiceRecordService, medicationPlanService, familyElderService, elderService,
                auditLogService, authorizationService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        UserContext.setUserId(9L);
        UserContext.setRole(UserContext.ROLE_FAMILY);

        elder.setId(1L);
        elder.setName("王秀兰");
        elder.setPhone("13800000001");
        // OPT-04：列表授权改为批量接口，模拟「候选集全部放行」的最简场景
        when(authorizationService.filterAllowedElders(anyLong(), anyString(), any(), anyString(), anyString()))
                .thenAnswer(invocation -> new java.util.ArrayList<>(
                        (java.util.Collection<Long>) invocation.getArgument(2)));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void listReturnsPagedRecordsWithElderPhone() throws Exception {
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));
        when(voiceRecordService.count(any())).thenReturn(2L);
        VoiceRecord record = new VoiceRecord();
        record.setId(5L);
        record.setElderId(1L);
        record.setStatus(7);
        record.setCreatedAt(LocalDateTime.now());
        when(voiceRecordService.list(any(Wrapper.class))).thenReturn(List.of(record));
        when(elderService.listByIds(List.of(1L))).thenReturn(List.of(elder));

        mockMvc.perform(get("/api/record/list")
                        .param("page", "2")
                        .param("size", "20")
                        .param("status", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.records[0].elderName").value("王秀兰"))
                .andExpect(jsonPath("$.data.records[0].elderPhone").value("13800000001"))
                .andExpect(jsonPath("$.data.stats.severe").value(2));
    }

    @Test
    void listBlocksElderIdThatIsNotBound() throws Exception {
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));

        mockMvc.perform(get("/api/record/list").param("elderId", "99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.records.length()").value(0));

        // 越权老人 ID 不会触发任何记录查询
        verify(voiceRecordService, never()).list(any(Wrapper.class));
    }

    @Test
    void alertsReturnsPagedRecordsWithElderCount() throws Exception {
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));
        when(voiceRecordService.count(any())).thenReturn(2L);
        when(voiceRecordService.listMaps(any(Wrapper.class)))
                .thenReturn(List.of(java.util.Map.of("elder_id", 1L)));
        VoiceRecord record = new VoiceRecord();
        record.setId(7L);
        record.setElderId(1L);
        record.setStatus(5);
        record.setAsrText("今天头晕");
        record.setCreatedAt(LocalDateTime.now());
        when(voiceRecordService.list(any(Wrapper.class))).thenReturn(List.of(record));
        when(elderService.listByIds(List.of(1L))).thenReturn(List.of(elder));

        mockMvc.perform(get("/api/record/alerts").param("page", "1").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(10))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.elderCount").value(1))
                .andExpect(jsonPath("$.data.records[0].elderName").value("王秀兰"))
                .andExpect(jsonPath("$.data.records[0].statusDesc").value("需关注"))
                .andExpect(jsonPath("$.data.records[0].asrText").value("今天头晕"));
    }
}
