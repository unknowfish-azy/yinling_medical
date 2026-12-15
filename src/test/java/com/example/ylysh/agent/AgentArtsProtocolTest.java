package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AgentArts 接入契约测试：运行时健康检查、请求形状兼容、智能体卡片与 MCP 配置。
 * 这些字段直接决定平台能否探活、能否解析回复、能否按读写标记要求确认，逐项锁定。
 */
@DisplayName("AgentArts 接入契约")
class AgentArtsProtocolTest {

    @Test
    @DisplayName("健康检查：状态为 Healthy 并带时间戳")
    void pingCarriesHealthyStatus() {
        Map<String, Object> body = AgentArtsProtocol.ping(1_700_000_000L);

        assertEquals(AgentArtsProtocol.HEALTHY, body.get("status"));
        assertEquals(1_700_000_000L, body.get("time_of_last_update"));
    }

    @Test
    @DisplayName("取问题：message / query / messages 三种形状都能取到最后一条用户内容")
    void extractsMessageFromAllShapes() {
        assertEquals("今天吃药了吗", AgentArtsProtocol.extractMessage(Map.of("message", " 今天吃药了吗 ")));
        assertEquals("风险如何", AgentArtsProtocol.extractMessage(Map.of("query", "风险如何")));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("messages", List.of(
                Map.of("role", "system", "content", "你是照护助手"),
                Map.of("role", "user", "content", "李建国今天有风险吗")));
        assertEquals("李建国今天有风险吗", AgentArtsProtocol.extractMessage(payload));
        assertTrue(AgentArtsProtocol.isOpenAiStyle(payload));

        assertFalse(AgentArtsProtocol.isOpenAiStyle(Map.of("message", "你好")));
        assertEquals("", AgentArtsProtocol.extractMessage(Map.of()));
        assertEquals("", AgentArtsProtocol.extractMessage(null));
    }

    @Test
    @DisplayName("会话与老人：请求头优先，非法 elderId 不抛异常")
    void extractsSessionAndElderId() {
        assertEquals("header-1", AgentArtsProtocol.extractSessionId(Map.of("sessionId", "body-1"), "header-1"));
        assertEquals("body-1", AgentArtsProtocol.extractSessionId(Map.of("sessionId", "body-1"), " "));
        assertEquals("", AgentArtsProtocol.extractSessionId(Map.of(), null));

        assertEquals(12L, AgentArtsProtocol.extractElderId(Map.of("elderId", "12")));
        assertEquals(13L, AgentArtsProtocol.extractElderId(Map.of("elder_id", "13")));
        assertNull(AgentArtsProtocol.extractElderId(Map.of("elderId", "abc")));
        assertNull(AgentArtsProtocol.extractElderId(null));
    }

    @Test
    @DisplayName("写操作确认：布尔与字符串两种写法都识别")
    void extractsConfirmFlag() {
        assertTrue(AgentArtsProtocol.extractConfirm(Map.of("confirm", true)));
        assertTrue(AgentArtsProtocol.extractConfirm(Map.of("confirm", "true")));
        assertFalse(AgentArtsProtocol.extractConfirm(Map.of("confirm", "false")));
        assertFalse(AgentArtsProtocol.extractConfirm(null));
    }

    @Test
    @DisplayName("自建响应保留轨迹与来源；OpenAI 响应结构符合 chat.completion")
    void buildsBothResponseShapes() {
        Map<String, Object> simple = AgentArtsProtocol.runtimeResponse("答复", "s-1", 9L,
                List.of(Map.of("tool", "risk.score")), "llm");
        assertEquals("答复", simple.get("response"));
        assertEquals("s-1", simple.get("sessionId"));
        assertEquals(9L, simple.get("elderId"));
        assertEquals("llm", simple.get("provider"));
        assertTrue(simple.get("steps") instanceof List<?>);

        Map<String, Object> openAi = AgentArtsProtocol.openAiCompletion("deepseek-v3", "答复", 1_700_000_000L);
        assertEquals("chat.completion", openAi.get("object"));
        assertEquals("deepseek-v3", openAi.get("model"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> choices = (List<Map<String, Object>>) openAi.get("choices");
        assertEquals("stop", choices.get(0).get("finish_reason"));
        @SuppressWarnings("unchecked")
        Map<String, Object> message = (Map<String, Object>) choices.get(0).get("message");
        assertEquals("assistant", message.get("role"));
        assertEquals("答复", message.get("content"));

        Map<String, Object> fallback = AgentArtsProtocol.openAiCompletion("", "x", 1L);
        assertEquals(McpProtocol.SERVER_NAME, fallback.get("model"), "未指定模型时回落到服务名，便于平台识别");
    }

    @Test
    @DisplayName("智能体卡片：工具数、写操作数与确认标记与实际注册表一致")
    void agentCardReflectsRegistry() {
        List<Map<String, Object>> tools = List.of(
                Map.of("name", "risk.score", "title", "风险评分", "description", "计算风险", "mutating", false),
                Map.of("name", "workorder.create", "title", "建单", "description", "转社区", "mutating", true));

        Map<String, Object> card = AgentArtsProtocol.agentCard(tools, "p2026-12", Map.of("mcp", "POST /api/agent/mcp"));

        assertEquals(AgentArtsProtocol.CARD_SCHEMA, card.get("schemaVersion"));
        assertEquals(McpProtocol.SERVER_NAME, card.get("name"));
        assertEquals("p2026-12", card.get("promptVersion"));

        @SuppressWarnings("unchecked")
        Map<String, Object> capabilities = (Map<String, Object>) card.get("capabilities");
        assertEquals(2, capabilities.get("tools"));
        assertEquals(1, capabilities.get("mutatingTools"));
        assertEquals(true, capabilities.get("humanInTheLoop"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) card.get("tools");
        assertEquals(true, items.get(1).get("requiresConfirmation"), "写工具必须显式要求确认");
        assertEquals(false, items.get(0).get("requiresConfirmation"));
    }

    @Test
    @DisplayName("MCP 配置：Streamable HTTP + 请求头鉴权，未配密钥时不带 headers")
    void buildsMcpConfig() {
        Map<String, Object> config = AgentArtsProtocol.mcpConfig("https://demo.example.com/api/agent/mcp", "k-1");

        @SuppressWarnings("unchecked")
        Map<String, Object> servers = (Map<String, Object>) config.get("mcpServers");
        @SuppressWarnings("unchecked")
        Map<String, Object> server = (Map<String, Object>) servers.get(McpProtocol.SERVER_NAME);
        assertEquals("streamableHttp", server.get("type"));
        assertEquals("https://demo.example.com/api/agent/mcp", server.get("url"));
        assertEquals(60, server.get("timeout"));
        @SuppressWarnings("unchecked")
        Map<String, Object> headers = (Map<String, Object>) server.get("headers");
        assertEquals("k-1", headers.get("X-Mcp-Api-Key"));

        Map<String, Object> plainConfig = AgentArtsProtocol.mcpConfig("https://demo.example.com/api/agent/mcp", "");
        @SuppressWarnings("unchecked")
        Map<String, Object> noAuth = (Map<String, Object>) plainConfig.get("mcpServers");
        @SuppressWarnings("unchecked")
        Map<String, Object> plainServer = (Map<String, Object>) noAuth.get(McpProtocol.SERVER_NAME);
        assertFalse(plainServer.containsKey("headers"), "没有密钥就不要生成空 headers");
    }
}
