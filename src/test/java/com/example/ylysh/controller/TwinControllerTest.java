package com.example.ylysh.controller;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.response.TwinSnapshot;
import com.example.ylysh.service.AuthorizationService;
import com.example.ylysh.service.TwinSnapshotService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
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
 * 数字孪生快照接口测试：只读聚合 + 归属权限校验。
 */
@ExtendWith(MockitoExtension.class)
class TwinControllerTest {

    @Mock
    private TwinSnapshotService twinSnapshotService;
    @Mock
    private AuthorizationService authorizationService;

    private MockMvc mockMvc() {
        return MockMvcBuilders.standaloneSetup(new TwinController(twinSnapshotService, authorizationService))
                .build();
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    @DisplayName("已绑定老人可读取数字孪生快照")
    void snapshotReturnsAggregatedState() throws Exception {
        UserContext.setUserId(9L);
        UserContext.setRole(UserContext.ROLE_FAMILY);
        when(authorizationService.canAccessAndAudit(anyLong(), anyString(), anyLong(), anyString(),
                anyString(), anyString(), anyString())).thenReturn(true);
        when(twinSnapshotService.snapshot(1L)).thenReturn(sampleSnapshot());

        mockMvc().perform(get("/api/twin/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.subject.displayName").value("王秀兰"))
                .andExpect(jsonPath("$.data.devices[0].deviceSn").value("BOX-1"))
                .andExpect(jsonPath("$.data.freshness.overall").value("fresh"));
    }

    @Test
    @DisplayName("非绑定老人返回失败且不调用聚合服务")
    void snapshotRejectsUnauthorized() throws Exception {
        UserContext.setUserId(9L);
        UserContext.setRole(UserContext.ROLE_FAMILY);
        when(authorizationService.canAccessAndAudit(anyLong(), anyString(), anyLong(), anyString(),
                anyString(), anyString(), anyString())).thenReturn(false);

        mockMvc().perform(get("/api/twin/2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.data").doesNotExist());

        verify(twinSnapshotService, never()).snapshot(any());
    }

    private TwinSnapshot sampleSnapshot() {
        return new TwinSnapshot(
                new TwinSnapshot.Subject(1L, 10L, "王秀兰", "active", "elder"),
                List.of(new TwinSnapshot.Device("BOX-1", "box", "药盒", 1, 88, "1.2.0",
                        LocalDateTime.now().minusHours(1), "fresh")),
                List.of(),
                List.of(),
                new TwinSnapshot.Medication(0, List.of()),
                new TwinSnapshot.Freshness("fresh", null, null, "no-data"));
    }
}
