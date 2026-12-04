package com.example.ylysh.controller;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CareMessage;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CareMessageService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.VisitEvidenceService;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 家属端会话与上门照片的权限边界。
 * <p>
 * 会话内容与居家照片都属于老人隐私，判据只有一个：这位老人是否绑定在当前家属账号下。
 * 拿到老人 ID 不等于有权看，这条边界必须用测试钉住。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FamilyCareMessageControllerTest {

    private static final Long FAMILY_USER_ID = 9L;
    private static final Long BOUND_ELDER_ID = 1L;
    private static final Long OTHER_ELDER_ID = 2L;

    @Mock
    private CareMessageService careMessageService;
    @Mock
    private VisitEvidenceService visitEvidenceService;
    @Mock
    private FamilyElderService familyElderService;
    @Mock
    private FamilyUserService familyUserService;
    @Mock
    private AuditLogService auditLogService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        FamilyCareMessageController controller = new FamilyCareMessageController(
                careMessageService, visitEvidenceService, familyElderService, familyUserService, auditLogService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        UserContext.setUserId(FAMILY_USER_ID);
        UserContext.setRole(UserContext.ROLE_FAMILY);
        when(familyElderService.elderIdsOf(FAMILY_USER_ID)).thenReturn(List.of(BOUND_ELDER_ID));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("未绑定老人：会话请求被拒绝，且不会去查消息")
    void messagesOfUnboundElderIsDenied() throws Exception {
        mockMvc.perform(get("/api/family/care/elders/" + OTHER_ELDER_ID + "/messages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.message").value("无权查看该老人的沟通记录"));

        verify(careMessageService, never()).thread(anyLong(), anyInt());
    }

    @Test
    @DisplayName("已绑定老人：返回会话与未读数，GET 本身不写库")
    void messagesOfBoundElderReturnsThread() throws Exception {
        CareMessage message = new CareMessage();
        message.setId(1L);
        message.setSenderRole("community");
        message.setSenderName("李网格");
        message.setContent("明天上午上门");
        when(careMessageService.thread(BOUND_ELDER_ID, 100)).thenReturn(List.of(message));
        when(careMessageService.unreadForFamily(BOUND_ELDER_ID)).thenReturn(2L);

        mockMvc.perform(get("/api/family/care/elders/" + BOUND_ELDER_ID + "/messages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.messages[0].content").value("明天上午上门"))
                .andExpect(jsonPath("$.data.messages[0].fromCommunity").value(true))
                .andExpect(jsonPath("$.data.unreadFamily").value(2));

        // 已读由前端显式调用 /messages/read，GET 不产生副作用
        verify(careMessageService, never()).markReadByFamily(anyLong());
    }

    @Test
    @DisplayName("家属发消息以自己的身份落库，不能借社区名义")
    void familyMessageUsesFamilyRole() throws Exception {
        com.example.ylysh.entity.FamilyUser user = new com.example.ylysh.entity.FamilyUser();
        user.setId(FAMILY_USER_ID);
        user.setUsername("lw");
        user.setNickname("李伟");
        when(familyUserService.getById(FAMILY_USER_ID)).thenReturn(user);

        CareMessage saved = new CareMessage();
        saved.setId(2L);
        saved.setSenderRole("family");
        saved.setSenderName("李伟");
        saved.setContent("麻烦上门看一下");
        when(careMessageService.append(eq(BOUND_ELDER_ID), any(), any(), eq("family"),
                eq(FAMILY_USER_ID), eq("李伟"), eq("麻烦上门看一下"))).thenReturn(saved);

        mockMvc.perform(post("/api/family/care/elders/" + BOUND_ELDER_ID + "/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"麻烦上门看一下\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.senderRole").value("family"))
                .andExpect(jsonPath("$.data.fromFamily").value(true));

        verify(auditLogService).record(eq("family.message.send"), eq("elder"),
                eq(BOUND_ELDER_ID), anyString(), eq(BOUND_ELDER_ID));
    }

    @Test
    @DisplayName("上门照片：老人未绑定时拒绝，连文件都不查")
    void evidenceFileOfUnboundElderIsDenied() throws Exception {
        com.example.ylysh.entity.CommunityVisitEvidence evidence = new com.example.ylysh.entity.CommunityVisitEvidence();
        evidence.setId(7L);
        evidence.setElderId(OTHER_ELDER_ID);
        evidence.setFilePath("/var/upload/visit/visit-x.jpg");
        when(visitEvidenceService.getById(7L)).thenReturn(evidence);

        mockMvc.perform(get("/api/family/care/evidence/7/file"))
                .andExpect(status().isForbidden());

        verify(visitEvidenceService, never()).fileOf(anyLong());
    }
}
