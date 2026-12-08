package com.example.ylysh.controller;

import com.example.ylysh.agent.AgentImageRecognizer;
import com.example.ylysh.agent.AgentPersona;
import com.example.ylysh.agent.CareAgentService;
import com.example.ylysh.agent.StreamReplayCache;
import com.example.ylysh.common.GlobalExceptionHandler;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.AgentEvaluationService;
import com.example.ylysh.service.AgentFeedbackService;
import com.example.ylysh.service.AgentMetricsService;
import com.example.ylysh.service.AgentPendingActionService;
import com.example.ylysh.service.AgentTrajectoryService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderPreferenceService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.ProactiveCareService;
import com.example.ylysh.service.ProactiveDialogService;
import com.example.ylysh.service.ShortTtsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V09 回归：{@code POST /api/agent/chat} 收到非法 JSON 必须被拒绝（400/500），
 * 不能回 200 —— 监控与部署校验只能看到状态码，200 会把参数错误误判成成功。
 * <p>
 * 同时锁定边界：空请求体、字段缺失、普通业务失败仍走 {@code 200 + code:1}，
 * 避免修复把业务失败一起抬成 4xx。
 */
@ExtendWith(MockitoExtension.class)
class AgentChatBadRequestTest {

    @Mock
    private CareAgentService careAgentService;
    @Mock
    private ProactiveCareService proactiveCareService;
    @Mock
    private ProactiveDialogService proactiveDialogService;
    @Mock
    private LlmClientService llmClientService;
    @Mock
    private ShortTtsService shortTtsService;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private AgentPendingActionService pendingActionService;
    @Mock
    private RateLimitService rateLimitService;
    @Mock
    private StreamReplayCache replayCache;
    @Mock
    private AgentMetricsService metricsService;
    @Mock
    private AgentFeedbackService feedbackService;
    @Mock
    private AgentEvaluationService evaluationService;
    @Mock
    private AgentTrajectoryService trajectoryService;
    @Mock
    private ElderPreferenceService preferenceService;
    @Mock
    private FamilyElderService familyElderService;
    @Mock
    private AgentImageRecognizer imageRecognizer;
    @Mock
    private AgentPersona persona;

    private MockMvc mockMvc;
    private AgentController controller;

    @BeforeEach
    void setUp() {
        controller = new AgentController(
                careAgentService, proactiveCareService, proactiveDialogService,
                llmClientService, shortTtsService, auditLogService,
                pendingActionService, rateLimitService, replayCache,
                metricsService, feedbackService, evaluationService,
                trajectoryService, preferenceService, familyElderService,
                imageRecognizer, persona);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        UserContext.setUserId(9L);
        UserContext.setRole(UserContext.ROLE_FAMILY);
    }

    @AfterEach
    void tearDown() {
        controller.shutdownExecutor();
    }

    @Test
    @DisplayName("V09 原失败场景：非法 JSON 返回 400 被拒绝")
    void badJsonReturns400() throws Exception {
        mockMvc.perform(post("/api/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.message").value("请求参数格式不正确，请检查后重试"));
    }

    @Test
    @DisplayName("边界：字段类型错误同样返回 400")
    void typeMismatchReturns400() throws Exception {
        mockMvc.perform(post("/api/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"你好\",\"elderId\":\"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1));
    }

    @Test
    @DisplayName("正常场景：合法请求体返回 200 + code 0")
    void validBodyPasses() throws Exception {
        when(rateLimitService.tryAcquire(anyString(), anyInt(), anyLong())).thenReturn(true);
        when(careAgentService.chat(anyString(), any(), anyBoolean(), anyString(),
                anyString(), anyString(), anyString(), any()))
                .thenReturn(Map.of("reply", "你好，我是小犀"));

        mockMvc.perform(post("/api/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"你好\",\"elderId\":1,\"sessionId\":\"v09-ok\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("边界：空请求体按业务失败返回 200，不被误判为 400")
    void emptyBodyStaysBusinessFailure() throws Exception {
        mockMvc.perform(post("/api/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.message").value("请求内容不能为空"));
    }

    @Test
    @DisplayName("边界：缺少必填请求参数返回 400")
    void missingRequiredParamReturns400() throws Exception {
        mockMvc.perform(get("/api/agent/preferences"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1));
    }

    @Test
    @DisplayName("边界：请求参数类型错误返回 400")
    void paramTypeMismatchReturns400() throws Exception {
        mockMvc.perform(get("/api/agent/preferences").param("elderId", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1));
    }
}
