package com.example.ylysh.agent;

import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.HuaweiCloudService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@DisplayName("语音指令编排：导航直达、业务交给智能体、待确认与 ASR 降级")
class VoiceCommandServiceTest {

    private CareAgentService careAgentService;
    private HuaweiCloudService huaweiCloudService;
    private AgentToolRegistry toolRegistry;
    private VoiceCommandService service;

    @BeforeEach
    void setUp() {
        careAgentService = Mockito.mock(CareAgentService.class);
        huaweiCloudService = Mockito.mock(HuaweiCloudService.class);
        toolRegistry = Mockito.mock(AgentToolRegistry.class);
        AuditLogService auditLogService = Mockito.mock(AuditLogService.class);
        AgentPersona persona = new AgentPersona("小铃", "数字护士", "华为云", "", "小铃,银铃,药守");
        when(toolRegistry.describe()).thenReturn(List.of());
        service = new VoiceCommandService(careAgentService, huaweiCloudService,
                toolRegistry, persona, auditLogService);
    }

    @Test
    @DisplayName("「打开预警页面」直接返回导航，不进入问答")
    void navigationBypassesChat() {
        Map<String, Object> data = service.handle(Map.of("text", "小铃，帮我打开预警页面"));

        assertEquals("NAVIGATE", data.get("kind"));
        assertEquals("/alerts", ((Map<?, ?>) data.get("navigation")).get("path"));
        assertEquals("已为你打开「异常预警监控」。", data.get("spoken"));
        Mockito.verifyNoInteractions(careAgentService);
    }

    @Test
    @DisplayName("业务指令交给智能体，并把「待确认」翻译成语音提示")
    void delegatesToAgentAndSpeaksConfirmation() {
        when(careAgentService.chat(anyString(), any(), anyBoolean(), any(), anyString(), anyString(),
                anyString(), any())).thenReturn(Map.of(
                "reply", "将新增用药计划：阿司匹林，早上 8 点。",
                "pendingAction", Map.of("tool", "plan.create", "id", 9),
                "sessionId", "s-1"));

        Map<String, Object> data = service.handle(Map.of(
                "text", "帮我添加阿司匹林，早上八点，一次一片",
                "elderId", 1));

        assertEquals("chat", data.get("kind"));
        assertEquals("s-1", data.get("sessionId"));
        assertTrue(String.valueOf(data.get("reply")).contains("请说「确认」"));
        assertTrue(String.valueOf(data.get("spoken")).contains("确认"));
        Map<?, ?> voice = (Map<?, ?>) data.get("voice");
        Map<?, ?> intent = (Map<?, ?>) voice.get("intent");
        assertEquals("plan.create", intent.get("tool"));
        assertEquals(true, intent.get("needsConfirm"));
    }

    @Test
    @DisplayName("「你能做什么」返回页面导航与功能示例，不调用智能体")
    void helpReturnsCatalog() {
        Map<String, Object> data = service.handle(Map.of("text", "你都能做什么"));

        assertEquals("HELP", data.get("kind"));
        Map<?, ?> catalog = (Map<?, ?>) data.get("voiceCatalog");
        assertEquals(VoiceCommandCatalog.modules().size(), catalog.get("moduleCount"));
        assertTrue(String.valueOf(data.get("reply")).contains("打开预警页面"));
        Mockito.verifyNoInteractions(careAgentService);
    }

    @Test
    @DisplayName("云端 ASR 未配置时返回可降级提示，而不是抛错")
    void audioDegradesWhenSpeechNotConfigured() {
        when(huaweiCloudService.isConfigured()).thenReturn(false);
        MockMultipartFile file = new MockMultipartFile("file", "speech.wav",
                "audio/wav", "fake".getBytes(StandardCharsets.UTF_8));

        Map<String, Object> data = service.handleAudio(file, Map.of());

        assertEquals("ASR_UNAVAILABLE", data.get("kind"));
        assertEquals(true, data.get("degraded"));
        assertEquals(true, data.get("browserFallback"));
        assertFalse(String.valueOf(data.get("reply")).isBlank());
    }

    @Test
    @DisplayName("状态接口同时给出云端与浏览器两种能力，前端据此提示")
    void statusDescribesModes() {
        when(huaweiCloudService.isConfigured()).thenReturn(false);

        Map<String, Object> status = service.status();

        assertEquals("browser", status.get("mode"));
        assertEquals(true, status.get("browserAsr"));
        assertEquals(true, status.get("degraded"));
        assertTrue(((List<?>) status.get("wakeWords")).contains("小铃"));
        assertTrue((Integer) status.get("knowledgeKeywords") > 100,
                "语音状态应暴露与文本共用的知识关键词规模：" + status.get("knowledgeKeywords"));
    }
}