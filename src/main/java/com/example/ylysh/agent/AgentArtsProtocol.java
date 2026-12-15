package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 华为云 AgentArts（智果）智能体平台的接入契约。
 * <p>
 * 只做「内部结构 → 平台契约」的翻译，不碰权限、不碰数据库，便于单测。
 * 对齐两份官方材料：
 * <ul>
 *   <li>高代码托管：{@code agentarts-sdk} 的运行时约定 {@code GET /ping}、{@code POST /invocations}；</li>
 *   <li>低代码接入：自定义 MCP 的 Streamable HTTP 配置（{@code mcpServers} JSON）。</li>
 * </ul>
 * 平台侧字段以官方文档为准；这里只在本地做形状转换，避免把平台细节散落到控制器里。
 */
public final class AgentArtsProtocol {

    /** 智能体卡片版本：平台/评审按这个版本识别清单结构 */
    public static final String CARD_SCHEMA = "agentarts/agent-card/v1";

    /** 运行时健康状态：与 agentarts-sdk 的 /ping 返回保持一致 */
    public static final String HEALTHY = "Healthy";

    /** 运行时入参里可能出现的「用户问题」字段，按优先级排列 */
    private static final List<String> MESSAGE_KEYS = List.of("message", "query", "input", "prompt");

    private AgentArtsProtocol() {
    }

    /** 健康检查响应：字段名与 agentarts-sdk 一致，平台据此判定实例就绪 */
    public static Map<String, Object> ping(long epochSeconds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", HEALTHY);
        body.put("time_of_last_update", epochSeconds);
        return body;
    }

    /**
     * 从运行时请求体中取出用户问题。
     * <p>
     * 平台托管（Managed Agents）会下发 OpenAI 兼容的 {@code messages} 数组；
     * 自建调用方通常直接传 {@code message} / {@code query}。两种都接收，
     * 取最后一条 user 内容，避免把系统提示词当成用户问题。
     */
    public static String extractMessage(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return "";
        }
        for (String key : MESSAGE_KEYS) {
            Object value = payload.get(key);
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value).trim();
            }
        }
        Object messages = payload.get("messages");
        if (messages instanceof List<?> list) {
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i) instanceof Map<?, ?> message) {
                    Object role = message.get("role");
                    if (role != null && !"user".equals(String.valueOf(role))) {
                        continue;
                    }
                    Object content = message.get("content");
                    if (content != null && !String.valueOf(content).isBlank()) {
                        return String.valueOf(content).trim();
                    }
                }
            }
        }
        return "";
    }

    /** 是否 OpenAI 兼容请求；是则按 chat.completion 形状返回，托管运行时才能解析 */
    public static boolean isOpenAiStyle(Map<String, Object> payload) {
        return payload != null && payload.get("messages") instanceof List<?>;
    }

    public static String extractSessionId(Map<String, Object> payload, String headerSessionId) {
        if (headerSessionId != null && !headerSessionId.isBlank()) {
            return headerSessionId.trim();
        }
        if (payload != null) {
            for (String key : List.of("sessionId", "conversationId", "conversation_id")) {
                Object value = payload.get(key);
                if (value != null && !String.valueOf(value).isBlank()) {
                    return String.valueOf(value).trim();
                }
            }
        }
        return "";
    }

    /** elderId 只做类型转换，归属校验由调用链负责 */
    public static Long extractElderId(Map<String, Object> payload) {
        Object raw = null;
        if (payload != null) {
            raw = payload.get("elderId");
            if (raw == null) {
                raw = payload.get("elder_id");
            }
        }
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static boolean extractConfirm(Map<String, Object> payload) {
        if (payload == null) {
            return false;
        }
        Object raw = payload.get("confirm");
        if (raw == null) {
            raw = payload.get(McpProtocol.CONFIRM_KEY);
        }
        return raw instanceof Boolean bool ? bool : "true".equalsIgnoreCase(String.valueOf(raw));
    }

    public static String extractRole(Map<String, Object> payload) {
        Object raw = payload == null ? null : payload.get("role");
        return raw == null || String.valueOf(raw).isBlank() ? "safety" : String.valueOf(raw).trim();
    }

    /** 自建契约响应：保留查询轨迹、来源与降级信息，便于平台侧展示调用详情 */
    public static Map<String, Object> runtimeResponse(String reply, String sessionId, Long elderId,
                                                      Object steps, String provider) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("response", reply == null ? "" : reply);
        body.put("sessionId", sessionId);
        if (elderId != null) {
            body.put("elderId", elderId);
        }
        body.put("provider", provider == null ? "" : provider);
        body.put("steps", steps == null ? List.of() : steps);
        return body;
    }

    /** OpenAI 兼容响应：字段裁剪到托管运行时真正读取的部分 */
    public static Map<String, Object> openAiCompletion(String model, String content, long created) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", content == null ? "" : content);

        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("message", message);
        choice.put("finish_reason", "stop");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", "chatcmpl-agentarts-" + created);
        body.put("object", "chat.completion");
        body.put("created", created);
        body.put("model", model == null || model.isBlank() ? McpProtocol.SERVER_NAME : model);
        body.put("choices", List.of(choice));
        return body;
    }

    /**
     * 智能体卡片（Agent 资产清单）。
     * <p>
     * 这份清单同时用于两处：控制台手工建档时照抄字段；评审看「工具边界、写操作、评测口径」是否说清。
     * 工具直接取自运行时注册表，避免文档与实际能力漂移。
     *
     * @param tools        {@link AgentToolRegistry#describe()} 的结果
     * @param promptLabel  提示词版本标签
     * @param endpoints    实际可用的接入地址
     */
    public static Map<String, Object> agentCard(List<Map<String, Object>> tools,
                                                String promptLabel,
                                                Map<String, String> endpoints) {
        List<Map<String, Object>> toolItems = new ArrayList<>();
        int mutating = 0;
        if (tools != null) {
            for (Map<String, Object> tool : tools) {
                Map<String, Object> item = new LinkedHashMap<>(tool);
                // 平台侧需要显式的读写标记来要求人工确认，缺省按只读处理会放过写操作
                boolean write = Boolean.TRUE.equals(tool.get("mutating"));
                item.put("mutating", write);
                item.put("requiresConfirmation", write);
                if (write) {
                    mutating++;
                }
                toolItems.add(item);
            }
        }

        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("tools", toolItems.size());
        capabilities.put("mutatingTools", mutating);
        capabilities.put("mcp", true);
        capabilities.put("rag", true);
        capabilities.put("streaming", true);
        capabilities.put("humanInTheLoop", mutating > 0);

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("provider", "OpenAI 兼容（华为云 ModelArts Studio MaaS 可直连）");
        model.put("fallback", "本地规则编排（未配置大模型或调用失败时自动降级）");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("schemaVersion", CARD_SCHEMA);
        body.put("name", McpProtocol.SERVER_NAME);
        body.put("displayName", McpProtocol.TITLE);
        body.put("description", "面向居家养老的照护决策智能体：多模态证据 → 可解释风险 → 工具编排 → 社区协同处置 → 效果回写。");
        body.put("scenario", "elderly_medication_safety");
        body.put("version", McpProtocol.VERSION);
        body.put("promptVersion", promptLabel);
        body.put("language", "zh-CN");
        body.put("model", model);
        body.put("capabilities", capabilities);
        body.put("endpoints", endpoints == null ? Map.of() : endpoints);
        body.put("tools", toolItems);
        return body;
    }

    /**
     * AgentArts 自定义 MCP 的接入配置（控制台「创建 MCP → 空白创建 → JSON 编辑」可直接粘贴）。
     * <p>
     * 平台只认 HTTP/Streamable HTTP 的公网地址；带鉴权时通过 headers 传 API Key。
     */
    public static Map<String, Object> mcpConfig(String serverUrl, String apiKey) {
        Map<String, Object> headers = new LinkedHashMap<>();
        if (apiKey != null && !apiKey.isBlank()) {
            headers.put("X-Mcp-Api-Key", apiKey);
        }
        Map<String, Object> server = new LinkedHashMap<>();
        server.put("type", "streamableHttp");
        server.put("url", serverUrl);
        server.put("timeout", 60);
        server.put("disabled", false);
        if (!headers.isEmpty()) {
            server.put("headers", headers);
        }
        Map<String, Object> servers = new LinkedHashMap<>();
        servers.put(McpProtocol.SERVER_NAME, server);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("mcpServers", servers);
        return body;
    }
}
