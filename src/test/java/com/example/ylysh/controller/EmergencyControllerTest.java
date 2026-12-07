package com.example.ylysh.controller;

import com.example.ylysh.common.GlobalExceptionHandler;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.common.UserContext;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.IotSignatureService;
import com.example.ylysh.service.NotificationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 紧急呼救接口测试：归属校验、设备签名、限流、事务落库与投递状态追踪。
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
    @Mock
    private RateLimitService rateLimitService;
    @Mock
    private IotSignatureService iotSignatureService;
    @Mock
    private AuditLogService auditLogService;

    private MockMvc mockMvc;
    private EmergencyController controller;

    private final Elder elder = new Elder();
    private final Elder otherElder = new Elder();

    @BeforeEach
    void setUp() {
        controller = new EmergencyController(
                emergencyEventService, familyElderService, familyUserService,
                elderService, eventStreamService, communityWorkOrderService,
                notificationService, rateLimitService, iotSignatureService,
                auditLogService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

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

    // ===== B-R2：归属校验 =====

    @Test
    void listOnlyReturnsBoundEldersEvents() throws Exception {
        when(familyElderService.eldersOf(9L)).thenReturn(List.of(elder));

        EmergencyEvent own = event(11L, 1L, "王秀兰");
        EmergencyEvent stranger = event(12L, 2L, "李建国");
        // 历史脏数据：elderId 为空但姓名相同，P0 后不得再按姓名兜底放行
        EmergencyEvent legacy = event(13L, null, "王秀兰");
        when(emergencyEventService.list(any(Wrapper.class))).thenReturn(List.of(own, stranger, legacy));

        mockMvc.perform(get("/api/emergency/list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(11))
                .andExpect(jsonPath("$.data[0].phone").value("13800000001"));
    }

    @Test
    void handleWritesOperatorAndRemark() throws Exception {
        EmergencyEvent target = event(11L, 1L, "王秀兰");
        when(emergencyEventService.getById(11L)).thenReturn(target);
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));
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
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));

        mockMvc.perform(post("/api/emergency/12/handle")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remark\":\"越权处理\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));

        verify(emergencyEventService, never()).updateById(any());
    }

    @Test
    void ackWritesAckTimeAndNotifies() throws Exception {
        EmergencyEvent target = event(11L, 1L, "王秀兰");
        when(emergencyEventService.getById(11L)).thenReturn(target);
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));
        FamilyUser user = new FamilyUser();
        user.setId(9L);
        user.setNickname("小李");
        when(familyUserService.getById(9L)).thenReturn(user);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        when(emergencyEventService.updateById(any())).thenReturn(true);

        mockMvc.perform(post("/api/emergency/11/ack"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        verify(notificationService).ackByBizKey(eq(9L), eq("sos:11"), eq("小李"));
        verify(eventStreamService).publishToUsers(eq(List.of(9L)), eq("sos"), any());
    }

    @Test
    void ackRejectsEventOfUnboundElder() throws Exception {
        when(emergencyEventService.getById(12L)).thenReturn(event(12L, 2L, "李建国"));
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));

        mockMvc.perform(post("/api/emergency/12/ack"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));

        verify(emergencyEventService, never()).updateById(any());
    }

    @Test
    void sosRejectsElderIdNotBoundToLoginUser() throws Exception {
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":2,\"elderlyName\":\"李建国\"}"))
                .andExpect(status().isForbidden());

        verify(emergencyEventService, never()).saveSos(any());
        verify(notificationService, never())
                .notifyElderPrimary(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    // ===== G-R1：匿名呼救设备签名 =====

    @Test
    void anonymousSosWithoutSignatureRejectedWhenSignatureRequired() throws Exception {
        UserContext.clear();
        ReflectionTestUtils.setField(controller, "sosSignatureRequired", true);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"王秀兰\"}"))
                .andExpect(status().isForbidden());

        verify(emergencyEventService, never()).saveSos(any());
    }

    @Test
    void anonymousSosWithDeviceSignatureResolvesBoundElder() throws Exception {
        UserContext.clear();
        ReflectionTestUtils.setField(controller, "sosSignatureRequired", true);
        IotDevice device = new IotDevice();
        device.setDeviceSn("SN-1");
        device.setElderId(1L);
        when(iotSignatureService.verifySos(eq("SN-1"), anyLong(), eq("n1"), eq("sig")))
                .thenReturn(device);
        when(elderService.getById(1L)).thenReturn(elder);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        when(emergencyEventService.saveSos(any(EmergencyEvent.class))).thenReturn(78L);
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setOrderNo("WO-78");
        when(communityWorkOrderService.createOrder(eq(1L), eq("王秀兰"), eq("13800000001"),
                eq("sos"), anyString(), anyString(), eq("high"))).thenReturn(order);

        long nowSeconds = System.currentTimeMillis() / 1000;
        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-IoT-Timestamp", String.valueOf(nowSeconds))
                        .header("X-IoT-Nonce", "n1")
                        .header("X-IoT-Signature", "sig")
                        .content("{\"deviceSn\":\"SN-1\",\"elderlyName\":\"王秀兰\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").value(78));

        verify(iotSignatureService).verifySos(eq("SN-1"), anyLong(), eq("n1"), eq("sig"));
        verify(emergencyEventService).saveSos(any(EmergencyEvent.class));
        verify(notificationService).notifyElderPrimary(eq(1L), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void anonymousSosWithInvalidSignatureRejected() throws Exception {
        UserContext.clear();
        ReflectionTestUtils.setField(controller, "sosSignatureRequired", true);
        when(iotSignatureService.verifySos(eq("SN-1"), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("设备签名校验失败"));

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-IoT-Timestamp", String.valueOf(System.currentTimeMillis() / 1000))
                        .header("X-IoT-Nonce", "n1")
                        .header("X-IoT-Signature", "bad")
                        .content("{\"deviceSn\":\"SN-1\"}"))
                .andExpect(status().isForbidden());

        verify(emergencyEventService, never()).saveSos(any());
    }

    @Test
    void anonymousSosWithoutDeviceAllowedWhenSignatureOptional() throws Exception {
        UserContext.clear();
        // dev/eval 未强制签名时保留旧客户端降级路径
        when(elderService.getById(1L)).thenReturn(elder);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        when(emergencyEventService.saveSos(any(EmergencyEvent.class))).thenReturn(79L);
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setOrderNo("WO-79");
        when(communityWorkOrderService.createOrder(anyLong(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString())).thenReturn(order);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"王秀兰\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        verify(emergencyEventService).saveSos(any(EmergencyEvent.class));
    }

    // ===== G-R2：频率限制 =====

    @Test
    void sosRateLimitReturns429() throws Exception {
        ReflectionTestUtils.setField(controller, "sosRateLimitEnabled", true);
        ReflectionTestUtils.setField(controller, "sosRateLimit", 5);
        ReflectionTestUtils.setField(controller, "sosRateLimitWindowSeconds", 60);
        ReflectionTestUtils.setField(controller, "sosRateLimitIp", 10);
        ReflectionTestUtils.setField(controller, "sosRateLimitIpWindowSeconds", 60);
        // IP 维度超限：请求在归属校验前即被拒绝
        when(rateLimitService.tryAcquire(eq("sos:ip:127.0.0.1"), eq(10), eq(60000L))).thenReturn(false);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"王秀兰\"}"))
                .andExpect(status().isTooManyRequests());

        verify(emergencyEventService, never()).saveSos(any());
    }

    @Test
    void sosElderRateLimitReturns429WhenIpAllowed() throws Exception {
        ReflectionTestUtils.setField(controller, "sosRateLimitEnabled", true);
        ReflectionTestUtils.setField(controller, "sosRateLimit", 5);
        ReflectionTestUtils.setField(controller, "sosRateLimitWindowSeconds", 60);
        ReflectionTestUtils.setField(controller, "sosRateLimitIp", 10);
        ReflectionTestUtils.setField(controller, "sosRateLimitIpWindowSeconds", 60);
        // IP 放行、老人维度超限：双维度限流生效
        when(rateLimitService.tryAcquire(eq("sos:ip:127.0.0.1"), eq(10), eq(60000L))).thenReturn(true);
        when(rateLimitService.tryAcquire(eq("sos:manual:elder:1"), eq(5), eq(60000L))).thenReturn(false);
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"王秀兰\"}"))
                .andExpect(status().isTooManyRequests());

        verify(emergencyEventService, never()).saveSos(any());
    }

    // ===== B-R3：事务落库 + 投递状态可追踪 =====

    @Test
    void sosTriggersNotifyAndWorkOrderForBoundElder() throws Exception {
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));
        when(elderService.getById(1L)).thenReturn(elder);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        when(emergencyEventService.saveSos(any(EmergencyEvent.class))).thenReturn(77L);
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setOrderNo("WO-77");
        when(communityWorkOrderService.createOrder(eq(1L), eq("王秀兰"), eq("13800000001"),
                eq("sos"), anyString(), anyString(), eq("high"))).thenReturn(order);
        when(emergencyEventService.updateById(any())).thenReturn(true);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"前端传错的名字\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").value(77));

        ArgumentCaptor<EmergencyEvent> captor = ArgumentCaptor.forClass(EmergencyEvent.class);
        verify(emergencyEventService).saveSos(captor.capture());
        // 姓名以数据库为准，不采用请求体里的值
        assertThat(captor.getValue().getElderlyName()).isEqualTo("王秀兰");
        verify(eventStreamService).publishToUsers(eq(List.of(9L)), eq("sos"), any());
        verify(notificationService).notifyElderPrimary(eq(1L), anyString(), anyString(), anyString(), anyString());
        verify(communityWorkOrderService)
                .createOrder(eq(1L), eq("王秀兰"), eq("13800000001"), eq("sos"), any(), any(), eq("high"));
        // 通知/建单结果回写，便于追踪
        verify(emergencyEventService, times(2)).updateById(any());
    }

    @Test
    void notificationFailureStillReturnsOkAndMarksFailed() throws Exception {
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));
        when(elderService.getById(1L)).thenReturn(elder);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        when(emergencyEventService.saveSos(any(EmergencyEvent.class))).thenReturn(80L);
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setOrderNo("WO-80");
        when(communityWorkOrderService.createOrder(anyLong(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString())).thenReturn(order);
        doThrow(new RuntimeException("sms gateway down"))
                .when(notificationService)
                .notifyElderPrimary(anyLong(), anyString(), anyString(), anyString(), anyString());
        when(emergencyEventService.updateById(any())).thenReturn(true);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"王秀兰\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<EmergencyEvent> captor = ArgumentCaptor.forClass(EmergencyEvent.class);
        verify(emergencyEventService, times(2)).updateById(captor.capture());
        EmergencyEvent last = captor.getValue();
        assertThat(last.getNotifyStatus()).isEqualTo("failed");
        assertThat(last.getWorkOrderStatus()).isEqualTo("created");
        assertThat(last.getDeliveryFailReason()).contains("sms gateway down");
        verify(auditLogService).record(eq("emergency.notify.failed"), eq("emergency_event"),
                eq(80L), anyString(), eq(1L));
    }

    @Test
    void workOrderFailureTracksStatusAndAudit() throws Exception {
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));
        when(elderService.getById(1L)).thenReturn(elder);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        when(emergencyEventService.saveSos(any(EmergencyEvent.class))).thenReturn(81L);
        doThrow(new RuntimeException("workorder rpc timeout"))
                .when(communityWorkOrderService)
                .createOrder(anyLong(), anyString(), anyString(),
                        anyString(), anyString(), anyString(), anyString());
        when(emergencyEventService.updateById(any())).thenReturn(true);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"王秀兰\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<EmergencyEvent> captor = ArgumentCaptor.forClass(EmergencyEvent.class);
        verify(emergencyEventService, times(2)).updateById(captor.capture());
        EmergencyEvent last = captor.getValue();
        assertThat(last.getNotifyStatus()).isEqualTo("sent");
        assertThat(last.getWorkOrderStatus()).isEqualTo("failed");
        assertThat(last.getWorkOrderNo()).isNull();
        verify(auditLogService).record(eq("emergency.work_order.failed"), eq("emergency_event"),
                eq(81L), anyString(), eq(1L));
    }

    // ===== 幂等与时间窗 =====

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

        verify(emergencyEventService, never()).saveSos(any());
        verify(notificationService, never())
                .notifyElderPrimary(anyLong(), anyString(), anyString(), anyString(), anyString());
        verify(communityWorkOrderService, never())
                .createOrder(anyLong(), anyString(), anyString(),
                        anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void sosRejectsElderIdThatDoesNotExist() throws Exception {
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));
        when(elderService.getById(1L)).thenReturn(null);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"伪造\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));

        verify(emergencyEventService, never()).saveSos(any());
    }

    @Test
    void sosKeepsOriginalTimeForOfflineReplay() throws Exception {
        when(familyElderService.elderIdsOf(9L)).thenReturn(List.of(1L));
        when(elderService.getById(1L)).thenReturn(elder);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        when(emergencyEventService.saveSos(any(EmergencyEvent.class))).thenReturn(77L);
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setOrderNo("WO-77");
        when(communityWorkOrderService.createOrder(anyLong(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString())).thenReturn(order);
        LocalDateTime occurredAt = LocalDateTime.now().minusMinutes(10).withNano(0);

        mockMvc.perform(post("/api/emergency/sos")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"elderlyName\":\"王秀兰\",\"clientEventId\":\"sos-offline-2\","
                                + "\"createTime\":\"" + occurredAt.format(SOS_TIME) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<EmergencyEvent> captor = ArgumentCaptor.forClass(EmergencyEvent.class);
        verify(emergencyEventService).saveSos(captor.capture());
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
