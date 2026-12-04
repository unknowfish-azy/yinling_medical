package com.example.ylysh.controller;

import com.example.ylysh.common.UserContext;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.NotificationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 紧急呼救接口测试：数据权限、处理人/备注闭环、SSE 推送。
 */
@ExtendWith(MockitoExtension.class)
class EmergencyControllerTest {

    private static final DateTimeFormatter SOS_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Mock
    private EmergencyEventService emergencyEventService;
    @Mock
    private FamilyElderService familyElderService;
    @Mock
    private FamilyUserService familyUserService;
    @Mock
    private ElderService elderService;
    @Mock
    private EventStreamService eventStreamService;
    @Mock
    private CommunityWorkOrderService communityWorkOrderService;
    @Mock
    private NotificationService notificationService;

    private MockMvc mockMvc;

    private final Elder elder = new Elder();
    private final Elder otherElder = new Elder();

    @BeforeEach
    void setUp() {
        EmergencyController controller = new EmergencyController(
                emergencyEventService, familyElderService, familyUserService,
                elderService, eventStreamService, communityWorkOrderService, notificationService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        UserContext.setUserId(9L);
        UserContext.setRole(UserContext.ROLE_FAMILY);

        elder.setId(1L);
        elder.setName("王秀兰");
        elder.setPhone("13800000001");
        otherElder.setId(2L);
        otherElder.setName("李建国");
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void listOnlyReturnsBoundEldersEventsIncludingLegacyNameMatch() throws Exception {
        when(familyElderService.eldersOf(9L)).thenReturn(List.of(elder));

        EmergencyEvent own = event(11L, 1L, "王秀兰");
        EmergencyEvent stranger = event(12L, 2L, "李建国");
        EmergencyEvent legacy = event(13L, null, "王秀兰");
        when(emergencyEventService.list(any(Wrapper.class))).thenReturn(List.of(own, stranger, legacy));

        mockMvc.perform(get("/api/emergency/list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].id").value(11))
                .andExpect(jsonPath("$.data[0].phone").value("13800000001"))
                .andExpect(jsonPath("$.data[1].id").value(13));
    }

    @Test
    void handleWritesOperatorAndRemark() throws Exception {
        EmergencyEvent target = event(11L, 1L, "王秀兰");
        when(emergencyEventService.getById(11L)).thenReturn(target);
        when(familyElderService.eldersOf(9L)).thenReturn(List.of(elder));
        FamilyUser user = new FamilyUser();
        user.setId(9L);
        user.setNickname("小李");
        when(familyUserService.getById(9L)).thenReturn(user);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        when(emergencyEventService.updateById(any())).thenReturn(true);

        mockMvc.perform(post("/api/emergency/11/handle")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remark\":\"已电话联系，老人已服药\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<EmergencyEvent> captor = ArgumentCaptor.forClass(EmergencyEvent.class);
        verify(emergencyEventService).updateById(captor.capture());
        EmergencyEvent saved = captor.getValue();
        assertThat(saved.getStatus()).isEqualTo(1);
        assertThat(saved.getHandleBy()).isEqualTo("小李");
        assertThat(saved.getHandleRemark()).isEqualTo("已电话联系，老人已服药");
        assertThat(saved.getHandleTime()).isNotNull();
        assertThat(saved.getAckBy()).isEqualTo("小李");
        // 处理后实时通知绑定家属
        verify(eventStreamService).publishToUsers(eq(List.of(9L)), eq("sos"), any());
    }

    @Test
    void handleRejectsEventOfUnboundElder() throws Exception {
        when(emergencyEventService.getById(12L)).thenReturn(event(12L, 2L, "李建国"));
        when(familyElderService.eldersOf(9L)).thenReturn(List.of(elder));

        mockMvc.perform(post("/api/emergency/12/handle")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remark\":\"越权处理\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));

        verify(emergencyEventService, never()).updateById(any());
    }

    /**
     * 这个接口对设备端/老人端开放、不过鉴权拦截器，所以「没有 elderId 的请求」
     * 必须不能触达任何人：不能广播全站、不能建工单、不能发通知。
     * 否则任何人都能把任意文案推给所有在线家属（钓鱼 / 告警轰炸）。
     */
    @Test
    void sosWithoutElderIdKeepsRecordButNeverBroadcasts() throws Exception {
        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderlyName\":\"王秀兰\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        verify(emergencyEventService).save(any());
        verify(eventStreamService, never()).broadcast(any(), any());
        verify(eventStreamService, never()).publishToUsers(any(), any(), any());
        verify(notificationService, never())
                .notifyElderPrimary(any(), any(), any(), any(), any());
        verify(communityWorkOrderService, never())
                .createOrder(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void sosRejectsElderIdThatDoesNotExist() throws Exception {
        when(elderService.getById(999L)).thenReturn(null);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":999,\"elderlyName\":\"伪造\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));

        verify(emergencyEventService, never()).save(any());
    }

    @Test
    void sosNotifiesFamilyOfVerifiedElder() throws Exception {
        when(elderService.getById(1L)).thenReturn(elder);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"前端传错的名字\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<EmergencyEvent> captor = ArgumentCaptor.forClass(EmergencyEvent.class);
        verify(emergencyEventService).save(captor.capture());
        // 姓名以数据库为准，不采用请求体里的值
        assertThat(captor.getValue().getElderlyName()).isEqualTo("王秀兰");
        verify(eventStreamService).publishToUsers(eq(List.of(9L)), eq("sos"), any());
        verify(notificationService).notifyElderPrimary(eq(1L), any(), any(), any(), any());
        verify(communityWorkOrderService)
                .createOrder(eq(1L), eq("王秀兰"), eq("13800000001"), eq("sos"), any(), any(), eq("high"));
    }

    @Test
    void sosIsIdempotentByClientEventId() throws Exception {
        EmergencyEvent existing = event(77L, 1L, "王秀兰");
        existing.setClientEventId("sos-offline-1");
        when(emergencyEventService.getOne(any(), anyBoolean())).thenReturn(existing);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"王秀兰\",\"clientEventId\":\"sos-offline-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").value(77));

        verify(emergencyEventService, never()).save(any());
        verify(notificationService, never()).notifyElderPrimary(any(), any(), any(), any(), any());
        verify(communityWorkOrderService, never())
                .createOrder(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void sosKeepsOriginalTimeForOfflineReplay() throws Exception {
        when(elderService.getById(1L)).thenReturn(elder);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        LocalDateTime occurredAt = LocalDateTime.now().minusMinutes(10).withNano(0);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"王秀兰\",\"clientEventId\":\"sos-offline-2\","
                                + "\"createTime\":\"" + occurredAt.format(SOS_TIME) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<EmergencyEvent> captor = ArgumentCaptor.forClass(EmergencyEvent.class);
        verify(emergencyEventService).save(captor.capture());
        assertThat(captor.getValue().getCreateTime()).isEqualTo(occurredAt);
    }

    private EmergencyEvent event(Long id, Long elderId, String name) {
        EmergencyEvent event = new EmergencyEvent();
        event.setId(id);
        event.setElderId(elderId);
        event.setElderlyName(name);
        event.setStatus(0);
        event.setNotifyLevel(1);
        event.setCreateTime(LocalDateTime.now());
        return event;
    }
}
