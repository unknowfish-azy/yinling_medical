package com.example.ylysh.controller;

import com.example.ylysh.common.UserContext;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.CareMessage;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.CommunityVisitEvidence;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.AuthorizationService;
import com.example.ylysh.service.CareMessageService;
import com.example.ylysh.service.CommunityNotificationService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.CommunityWorkOrderEventService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.IotDeviceService;
import com.example.ylysh.service.IotEventService;
import com.example.ylysh.service.LocationService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.NotificationService;
import com.example.ylysh.service.RiskScoringService;
import com.example.ylysh.service.VisitEvidenceService;
import com.example.ylysh.service.VoiceRecordService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 社区工单闭环测试：建单 → 接单 → 完成，每一步都要求留痕（审计）并回写家属。
 * <p>
 * 同时验证跨社区越权拦截与重复接单的幂等保护，防止演示现场出现"同一工单被处理两次"。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CommunityControllerTest {

    private static final Long COMMUNITY_USER_ID = 11L;

    @Mock
    private CommunityWorkOrderService communityWorkOrderService;
    @Mock
    private CommunityUserService communityUserService;
    @Mock
    private ElderService elderService;
    @Mock
    private IotDeviceService iotDeviceService;
    @Mock
    private IotEventService iotEventService;
    @Mock
    private LocationService locationService;
    @Mock
    private VoiceRecordService voiceRecordService;
    @Mock
    private MedicationPlanService medicationPlanService;
    @Mock
    private RiskScoringService riskScoringService;
    @Mock
    private NotificationService notificationService;
    @Mock
    private EventStreamService eventStreamService;
    @Mock
    private FamilyElderService familyElderService;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private CommunityWorkOrderEventService eventService;
    @Mock
    private CommunityNotificationService notificationCenter;
    @Mock
    private VisitEvidenceService visitEvidenceService;
    @Mock
    private CareMessageService careMessageService;
    @Mock
    private AuthorizationService authorizationService;
    @Mock
    private com.example.ylysh.security.token.TokenVersionProvider tokenVersionProvider;

    private MockMvc mockMvc;
    private final Elder elder = new Elder();
    private final CommunityWorkOrder order = new CommunityWorkOrder();

    @BeforeEach
    void setUp() {
        CommunityController controller = new CommunityController(communityWorkOrderService,
                communityUserService, elderService, iotDeviceService, iotEventService, locationService,
                voiceRecordService, medicationPlanService, riskScoringService, notificationService,
                eventStreamService, familyElderService, auditLogService, eventService, notificationCenter,
                visitEvidenceService, careMessageService, authorizationService, tokenVersionProvider);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        UserContext.setUserId(COMMUNITY_USER_ID);
        UserContext.setRole(UserContext.ROLE_COMMUNITY);

        CommunityUser user = new CommunityUser();
        user.setId(COMMUNITY_USER_ID);
        user.setCommunity("幸福社区");
        user.setStatus(1);
        when(communityUserService.getById(COMMUNITY_USER_ID)).thenReturn(user);

        elder.setId(1L);
        elder.setName("王秀兰");
        elder.setPhone("13800000001");
        elder.setCommunity("幸福社区");
        when(elderService.list(any(Wrapper.class))).thenReturn(List.of(elder));
        when(elderService.getById(1L)).thenReturn(elder);

        order.setId(88L);
        order.setOrderNo("WO-20261112-001");
        order.setElderId(1L);
        order.setElderName("王秀兰");
        order.setTitle("连续两天疑似漏服");
        order.setStatus(0);
        order.setSlaMinutes(120);
        order.setDeadline(LocalDateTime.now().plusHours(2));
        order.setCreateTime(LocalDateTime.now());
        when(communityWorkOrderService.getById(88L)).thenReturn(order);
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        when(authorizationService.canAccess(anyLong(), anyString(), anyLong(), anyString(), anyString()))
                .thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("建单、接单、完成全流程均返回 code=0，并逐步写入审计日志")
    void fullLifecycleRecordsAuditTrail() throws Exception {
        when(communityWorkOrderService.count(any())).thenReturn(0L);
        when(communityWorkOrderService.createOrder(eq(1L), eq("王秀兰"), any(), eq("manual"),
                eq("连续两天疑似漏服"), any(), eq("medium"))).thenReturn(order);
        when(communityWorkOrderService.accept(88L, COMMUNITY_USER_ID)).thenReturn(true);
        when(communityWorkOrderService.finish(eq(88L), eq(COMMUNITY_USER_ID), any())).thenReturn(true);

        mockMvc.perform(post("/api/community/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"elderId\":1,\"title\":\"连续两天疑似漏服\",\"riskLevel\":\"medium\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.orderNo").value("WO-20261112-001"));

        mockMvc.perform(post("/api/community/orders/88/accept"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        mockMvc.perform(post("/api/community/orders/88/finish")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remark\":\"已上门确认并按周分装药盒\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        verify(auditLogService).record(eq("community.order.create"), eq("community_work_order"),
                eq(88L), anyString(), eq(1L));
        verify(auditLogService).record(eq("community.order.accept"), eq("community_work_order"),
                eq(88L), anyString(), eq(1L));
        verify(auditLogService).record(eq("community.order.finish"), eq("community_work_order"),
                eq(88L), anyString(), eq(1L));

        // 建单、接单、完成各回写一次家属，形成「发现-处置-知晓」闭环
        verify(notificationService, org.mockito.Mockito.times(3))
                .notifyElderFamily(eq(1L), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("重复接单返回失败提示，不会产生第二条接单审计")
    void duplicateAcceptIsRejected() throws Exception {
        when(communityWorkOrderService.accept(88L, COMMUNITY_USER_ID)).thenReturn(false);

        mockMvc.perform(post("/api/community/orders/88/accept"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.message").value("接单失败：工单已被他人接单或已完成"));

        verify(auditLogService, never()).record(eq("community.order.accept"), anyString(),
                any(), anyString(), any());
    }

    @Test
    @DisplayName("今日工作台聚合四类待办与重点老人，数字来自工单服务同一份数据")
    void todayAggregatesQueueViews() throws Exception {
        when(communityWorkOrderService.listVo(isNull(), eq(false), eq(COMMUNITY_USER_ID), any()))
                .thenReturn(List.of());
        when(voiceRecordService.list(any(Wrapper.class))).thenReturn(List.of());
        when(medicationPlanService.list(any(Wrapper.class))).thenReturn(List.of());
        when(iotDeviceService.list(any(Wrapper.class))).thenReturn(List.of());
        when(notificationCenter.unreadCount(COMMUNITY_USER_ID)).thenReturn(3L);

        mockMvc.perform(get("/api/community/today"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.summary.waitAccept").value(0))
                .andExpect(jsonPath("$.data.summary.unread").value(3))
                .andExpect(jsonPath("$.data.waitAccept").isArray())
                .andExpect(jsonPath("$.data.overdue").isArray())
                .andExpect(jsonPath("$.data.focusElders").isArray())
                .andExpect(jsonPath("$.data.updatedAt").exists());
    }

    @Test
    @DisplayName("工作台的重点老人数按风险分档算，不拿英文码比中文等级")
    void todayCountsHighRiskByBand() throws Exception {
        when(communityWorkOrderService.listVo(isNull(), eq(false), eq(COMMUNITY_USER_ID), any()))
                .thenReturn(List.of());
        when(voiceRecordService.list(any(Wrapper.class))).thenReturn(List.of());
        when(medicationPlanService.list(any(Wrapper.class))).thenReturn(List.of());
        when(iotDeviceService.list(any(Wrapper.class))).thenReturn(List.of());
        when(notificationCenter.unreadCount(any())).thenReturn(0L);
        // riskVo 下发的 level 是中文；旧代码拿 "high" 去比，永远数出 0 人
        when(riskScoringService.analyze(anyLong(), anyString(), anyList(), anyList()))
                .thenReturn(java.util.Map.of("score", 50L, "level", "高风险"));

        mockMvc.perform(get("/api/community/today"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.highRiskElders").value(1))
                .andExpect(jsonPath("$.data.focusElders[0].riskLevel").value("medium"))
                .andExpect(jsonPath("$.data.focusElders[0].band").value(1));
    }

    @Test
    @DisplayName("处理其他社区工单被拒绝，并记录越权审计")
    void acceptOrderOfAnotherCommunityIsDenied() throws Exception {
        order.setElderId(99L);
        when(communityWorkOrderService.getById(88L)).thenReturn(order);

        mockMvc.perform(post("/api/community/orders/88/accept"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.message").value("无权处理该工单"));

        verify(communityWorkOrderService, never()).accept(anyLong(), anyLong());
        verify(auditLogService).record(eq("community.order.accept.denied"), eq("community_work_order"),
                eq(88L), anyString(), isNull());
    }

    @Test
    @DisplayName("代登记家属回访：按当前登录社区人员的角色写事件并留审计")
    void confirmByStaffRecordsRoleAndAudit() throws Exception {
        CommunityUser staff = new CommunityUser();
        staff.setId(COMMUNITY_USER_ID);
        staff.setRealName("李网格");
        staff.setRole("grid");
        staff.setCommunity("幸福社区");
        staff.setStatus(1);
        when(communityUserService.getById(COMMUNITY_USER_ID)).thenReturn(staff);
        when(communityWorkOrderService.confirmByStaff(eq(88L), eq(COMMUNITY_USER_ID),
                eq("李网格"), eq("grid"), eq(1), any())).thenReturn(true);

        mockMvc.perform(post("/api/community/orders/88/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmStatus\":1,\"remark\":\"12:20 电话联系家属李伟，已告知处置情况\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        // 代登记不能用家属身份写事件，否则质量治理会把代登记算成家属真实反馈
        verify(communityWorkOrderService).confirmByStaff(eq(88L), eq(COMMUNITY_USER_ID),
                eq("李网格"), eq("grid"), eq(1), any());
        verify(auditLogService).record(eq("community.order.confirm"), eq("community_work_order"),
                eq(88L), anyString(), eq(1L));
    }

    @Test
    @DisplayName("回访结果只接受已确认或有异议，其他取值不落到数据库")
    void confirmRejectsUnknownStatus() throws Exception {
        mockMvc.perform(post("/api/community/orders/88/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmStatus\":9}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));

        verify(communityWorkOrderService, never()).confirmByStaff(anyLong(), anyLong(),
                any(), any(), anyInt(), any());
    }

    @Test
    @DisplayName("上传现场存证：返回 hasPhoto，且响应体里不含照片本地路径")
    void addEvidenceReturnsHasPhotoWithoutPath() throws Exception {
        CommunityVisitEvidence saved = new CommunityVisitEvidence();
        saved.setId(5L);
        saved.setKind("photo");
        saved.setFilePath("/var/upload/visit/visit-abc.jpg");
        saved.setNote("已上门确认服药");
        saved.setStaffName("李网格");
        saved.setCreatedAt(LocalDateTime.now());
        when(visitEvidenceService.save(eq(88L), eq(1L), eq("幸福社区"), eq(COMMUNITY_USER_ID),
                any(), any(), any(), any(), any(), any())).thenReturn(saved);
        when(communityWorkOrderService.canOperate(88L, COMMUNITY_USER_ID)).thenReturn(true);

        mockMvc.perform(multipart("/api/community/orders/88/evidence")
                        .file(new MockMultipartFile("photo", "door.jpg", "image/jpeg", new byte[]{1, 2, 3}))
                        .param("note", "已上门确认服药")
                        .param("latitude", "31.2304")
                        .param("longitude", "121.4737"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.hasPhoto").value(true))
                // 照片路径不能出现在任何接口响应里，读图必须走鉴权接口
                .andExpect(jsonPath("$.data.filePath").doesNotExist());

        verify(eventService).record(eq(88L), eq("evidence"), anyString(), eq(COMMUNITY_USER_ID),
                any(), any(), any());
        verify(auditLogService).record(eq("community.order.evidence"), eq("community_work_order"),
                eq(88L), anyString(), eq(1L));
    }

    @Test
    @DisplayName("非当前处理人上传存证被拒绝，不写事件也不落文件")
    void addEvidenceByNonOwnerIsDenied() throws Exception {
        when(communityWorkOrderService.canOperate(88L, COMMUNITY_USER_ID)).thenReturn(false);

        mockMvc.perform(multipart("/api/community/orders/88/evidence")
                        .file(new MockMultipartFile("photo", "door.jpg", "image/jpeg", new byte[]{1})))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.message").value("只有当前处理人可上传该工单存证"));

        verify(visitEvidenceService, never()).save(anyLong(), anyLong(), any(), anyLong(),
                any(), any(), any(), any(), any(), any());
        verify(eventService, never()).record(eq(88L), eq("evidence"), anyString(), anyLong(),
                any(), any(), any());
    }

    @Test
    @DisplayName("为其他社区工单上传存证被拒绝，不触碰文件存储")
    void addEvidenceOfAnotherCommunityIsDenied() throws Exception {
        order.setElderId(99L);

        mockMvc.perform(multipart("/api/community/orders/88/evidence")
                        .file(new MockMultipartFile("photo", "door.jpg", "image/jpeg", new byte[]{1})))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.message").value("无权为该工单上传存证"));

        verify(visitEvidenceService, never()).save(anyLong(), anyLong(), any(), anyLong(),
                any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("给家属留言：以 community 身份落库并留痕审计")
    void sendMessageUsesCommunityRole() throws Exception {
        CareMessage message = new CareMessage();
        message.setId(31L);
        message.setElderId(1L);
        message.setSenderRole("community");
        message.setSenderName("李网格");
        message.setContent("明天上午我们上门看看");
        when(careMessageService.append(eq(1L), isNull(), eq("幸福社区"), eq("community"),
                eq(COMMUNITY_USER_ID), any(), eq("明天上午我们上门看看"))).thenReturn(message);

        mockMvc.perform(post("/api/community/elders/1/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"明天上午我们上门看看\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.senderRole").value("community"))
                .andExpect(jsonPath("$.data.fromCommunity").value(true));

        verify(auditLogService).record(eq("community.message.send"), eq("elder"), eq(1L),
                anyString(), eq(1L));
        // 家属要知道有新留言，否则会话等于没发
        verify(notificationService).notifyElderFamily(eq(1L), anyString(), anyString(),
                anyString(), anyString());
    }

    @Test
    @DisplayName("给家属留言内容为空时拒绝，不写审计也不发提醒")
    void sendEmptyMessageIsRejected() throws Exception {
        when(careMessageService.append(anyLong(), any(), any(), anyString(), anyLong(), any(), any()))
                .thenThrow(new IllegalArgumentException("请输入消息内容"));

        mockMvc.perform(post("/api/community/elders/1/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"   \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.message").value("请输入消息内容"));

        verify(notificationService, never()).notifyElderFamily(anyLong(), anyString(), anyString(),
                anyString(), anyString());
    }

    @Test
    @DisplayName("今日待办的数量按全量算，不是列表的 8 条上限")
    void todayCountsAreNotCappedByListLimit() throws Exception {
        // 12 单在办、全部已超时：卡片要显示 12，列表只给前 8 条
        List<java.util.Map<String, Object>> orders = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            java.util.Map<String, Object> vo = new java.util.LinkedHashMap<>();
            vo.put("id", (long) i);
            vo.put("status", 0);
            vo.put("assigneeId", null);
            vo.put("riskLevel", "high");
            vo.put("remainingSeconds", -600L);
            vo.put("overdue", true);
            vo.put("title", "第 " + i + " 单");
            vo.put("elderName", "王秀兰");
            orders.add(vo);
        }
        when(communityWorkOrderService.listVo(any(), eq(false), any(), any())).thenReturn(orders);
        when(communityWorkOrderService.count(any())).thenReturn(0L);
        when(notificationCenter.unreadCount(any())).thenReturn(0L);
        when(riskScoringService.analyze(anyLong(), anyString(), anyList(), anyList()))
                .thenReturn(java.util.Map.of("score", 50L, "level", "medium"));

        mockMvc.perform(get("/api/community/today"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.overdue").value(12))
                .andExpect(jsonPath("$.data.summary.waitAccept").value(12))
                // 列表仍然只返回 8 条，避免把整页撑爆
                .andExpect(jsonPath("$.data.overdue.length()").value(8))
                .andExpect(jsonPath("$.data.waitAccept.length()").value(8));
    }

    @Test
    @DisplayName("没设 SLA 时限的工单不算超时：与工单列表用同一个 overdue 判据")
    void todayDoesNotTreatMissingDeadlineAsOverdue() throws Exception {
        java.util.Map<String, Object> noDeadline = new java.util.LinkedHashMap<>();
        noDeadline.put("id", 7L);
        noDeadline.put("status", 0);
        noDeadline.put("assigneeId", null);
        noDeadline.put("riskLevel", "low");
        // 没有 deadline 时 VO 给的是 0，不能据此判超时
        noDeadline.put("remainingSeconds", 0L);
        noDeadline.put("overdue", false);
        noDeadline.put("title", "无时限工单");
        noDeadline.put("elderName", "王秀兰");

        when(communityWorkOrderService.listVo(any(), eq(false), any(), any()))
                .thenReturn(List.of(noDeadline));
        when(communityWorkOrderService.count(any())).thenReturn(0L);
        when(notificationCenter.unreadCount(any())).thenReturn(0L);
        when(riskScoringService.analyze(anyLong(), anyString(), anyList(), anyList()))
                .thenReturn(java.util.Map.of("score", 50L, "level", "medium"));

        mockMvc.perform(get("/api/community/today"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.overdue").value(0))
                .andExpect(jsonPath("$.data.summary.dueSoon").value(0))
                .andExpect(jsonPath("$.data.summary.waitAccept").value(1));
    }
}
