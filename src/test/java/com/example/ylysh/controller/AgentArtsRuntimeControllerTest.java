package com.example.ylysh.controller;

import com.example.ylysh.agent.CareAgentService;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.AgentArtsInvocationService;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AgentArts 运行时端点测试：探活、鉴权、身份绑定与两种响应形状。
 * 重点验证「没配密钥不能被调用」「调用后不残留线程身份」这两个安全边界。
 */
@DisplayName("AgentArts 运行时端点")
class AgentArtsRuntimeControllerTest {

    private static final String KEY = "runtime-secret";

    private final CareAgentService careAgentService = mock(CareAgentService.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<Tracer> tracerProvider = mock(ObjectProvider.class);
    private final AgentArtsInvocationService invocationService =
            new AgentArtsInvocationService(careAgentService, tracerProvider);
    private final AgentArtsRuntimeController controller = new AgentArtsRuntimeController(invocationService);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        when(tracerProvider.getIfAvailable()).thenReturn(null);
        ReflectionTestUtils.setField(invocationService, "runtimeEnabled", true);
        ReflectionTestUtils.setField(invocationService, "runtimeApiKey", KEY);
        ReflectionTestUtils.setField(invocationService, "runtimeUserId", 7L);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("探活：未配置密钥也返回 Healthy，避免平台把配置缺失误判为实例崩溃")
    void pingAlwaysHealthy() throws Exception {
        ReflectionTestUtils.setField(invocationService, "runtimeApiKey", "");

        mockMvc.perform(get("/ping"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("Healthy"))
                .andExpect(jsonPath("$.time_of_last_update").isNumber());
    }

    @Test
    @DisplayName("鉴权：缺少或错误 API Key 一律 401")
    void rejectsMissingOrWrongKey() throws Exception {
        mockMvc.perform(post("/invocations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"今天吃药了吗\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/invocations")
                        .header("X-AgentArts-Api-Key", "guess")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"今天吃药了吗\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("身份：未配置运行账号时 503，明确提示缺哪一项")
    void requiresRuntimeUser() throws Exception {
        ReflectionTestUtils.setField(invocationService, "runtimeUserId", 0L);

        mockMvc.perform(post("/invocations")
                        .header("X-AgentArts-Api-Key", KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"今天吃药了吗\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("user-id")));
    }

    @Test
    @DisplayName("缺问题：400，而不是带着空问题去查库")
    void rejectsBlankMessage() throws Exception {
        mockMvc.perform(post("/invocations")
                        .header("X-AgentArts-Api-Key", KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("自建契约：返回答复与轨迹，且调用结束后清理线程身份")
    void returnsRuntimeResponseAndClearsContext() throws Exception {
        when(careAgentService.chat(anyString(), eq(9L), anyBoolean(), anyString(),
                anyString(), anyString(), anyString(), anyMap()))
                .thenReturn(Map.of("reply", "建议先关注李建国", "provider", "rule",
                        "steps", List.of(Map.of("tool", "risk.score"))));

        mockMvc.perform(post("/invocations")
                        .header("X-AgentArts-Api-Key", KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"今天先关注谁\",\"elderId\":9,\"sessionId\":\"s-9\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response").value("建议先关注李建国"))
                .andExpect(jsonPath("$.sessionId").value("s-9"))
                .andExpect(jsonPath("$.elderId").value(9))
                .andExpect(jsonPath("$.provider").value("rule"))
                .andExpect(jsonPath("$.steps[0].tool").value("risk.score"));

        assertThat(UserContext.getUserId()).isNull();
    }

    @Test
    @DisplayName("OpenAI 兼容：messages 入参按 chat.completion 返回，会话ID取平台请求头")
    void supportsOpenAiStylePayload() throws Exception {
        when(careAgentService.chat(eq("李建国今天有风险吗"), any(), anyBoolean(), eq("hw-session-1"),
                anyString(), anyString(), anyString(), anyMap()))
                .thenReturn(Map.of("reply", "风险偏高", "provider", "llm"));

        mockMvc.perform(post("/invocations")
                        .header("X-AgentArts-Api-Key", KEY)
                        .header("X-Hw-Agentarts-Session-Id", "hw-session-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"model\":\"deepseek-v3\",\"messages\":[{\"role\":\"user\",\"content\":\"李建国今天有风险吗\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.object").value("chat.completion"))
                .andExpect(jsonPath("$.model").value("deepseek-v3"))
                .andExpect(jsonPath("$.choices[0].message.content").value("风险偏高"));
    }

    @Test
    @DisplayName("开关：运行时关闭后 503，不再透传调用")
    void disabledRuntimeRejects() throws Exception {
        ReflectionTestUtils.setField(invocationService, "runtimeEnabled", false);

        mockMvc.perform(post("/invocations")
                        .header("X-AgentArts-Api-Key", KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"hi\"}"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    @DisplayName("异常：智能体抛错返回 500，不把堆栈暴露给平台")
    void invocationFailureReturns500() throws Exception {
        when(careAgentService.chat(any(), any(), anyBoolean(), any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("数据库不可用"));

        mockMvc.perform(post("/invocations")
                        .header("X-AgentArts-Api-Key", KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"hi\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("数据库不可用")));
    }
}

