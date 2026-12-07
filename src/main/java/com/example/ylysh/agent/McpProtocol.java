package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP（Model Context Protocol）JSON-RPC 2.0 报文构造。
 * <p>
 * 只负责「把内部结构翻译成符合 MCP 契约的报文」，不碰权限、不碰数据库、不碰审计。
 * 这样协议格式可以单测，业务编排单独可测，两边互不牵扯。
 * <p>
 * 支持的方法：{@code initialize}、{@code notifications/initialized}、{@code ping}、
 * {@code tools/list}、{@code tools/call}。全部走 HTTP POST 单端点（streamable HTTP，
 * 不提供 SSE 长连接，因此 {@code GET} 返回 405）。
 */
public final class McpProtocol {

    /** 本实现的版本号，写进 serverInfo，与提示词版本区分开 */
    public static final String VERSION = "1.0";

    /** 服务名，平台侧按这个名字识别 */
    public static final String SERVER_NAME = "ylysh-care-agent";

    public static final String TITLE = "灵犀守护 · 居家用药照护智能体";

    /** 最新协议版本；客户端没指定或指定了不认识的版本时回落这里 */
    public static final String LATEST_PROTOCOL = "2025-06-18";

    /** 可协商的协议版本，按发布时间倒序 */
    public static final List<String> SUPPORTED_PROTOCOLS =
            List.of("2025-06-18", "2025-03-26", "2024-11-05");

    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;
    public static final int INTERNAL_ERROR = -32603;

    /** 写操作在 arguments 里显式带上这个键，才允许真正落库 */
    public static final String CONFIRM_KEY = "confirm";

    private McpProtocol() {
    }

    public static Map<String, Object> result(Object id, Map<String, Object> result) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("result", result);
        return response;
    }

    public static Map<String, Object> error(Object id, int code, String message) {
        return error(id, code, message, null);
    }

    public static Map<String, Object> error(Object id, int code, String message, Map<String, Object> data) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        if (data != null && !data.isEmpty()) {
            error.put("data", data);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("error", error);
        return response;
    }

    /**
     * 版本协商：客户端请求的版本受支持就用它，否则用最新版。
     * 按 MCP 约定，服务端可以返回自己支持的版本，由客户端决定是否继续。
     */
    public static String negotiate(Object requested) {
        String version = requested == null ? "" : String.valueOf(requested).trim();
        return SUPPORTED_PROTOCOLS.contains(version) ? version : LATEST_PROTOCOL;
    }

    /**
     * initialize 响应：声明能力边界。
     * 只有 tools，没有 resources / prompts —— 文档里写了什么就声明什么。
     */
    public static Map<String, Object> initialize(Object id, Map<String, Object> params) {
        Object requested = params == null ? null : params.get("protocolVersion");
        Map<String, Object> tools = new LinkedHashMap<>();
        tools.put("listChanged", false);

        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("tools", tools);

        Map<String, Object> serverInfo = new LinkedHashMap<>();
        serverInfo.put("name", SERVER_NAME);
        serverInfo.put("title", TITLE);
        serverInfo.put("version", VERSION);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", negotiate(requested));
        result.put("capabilities", capabilities);
        result.put("serverInfo", serverInfo);
        // 平台会把这段说明注入自己的编排提示，写清边界比写清能力更重要
        result.put("instructions", "居家养老用药照护工具集：查老人档案、用药计划、依从率、"
                + "漏服与预警、风险评分、护理知识库、剂量合理性校验与社区工单。"
                + "elderId 只允许传当前账号已绑定的老人；写操作必须在 arguments 里带 confirm=true，"
                + "否则只返回待确认说明、不落库。返回的 content.text 是给人看的结论，"
                + "structuredContent 是结构化字段，引用数字请以 structuredContent 为准。");
        return result(id, result);
    }

    public static Map<String, Object> ping(Object id) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        return result(id, result);
    }

    /**
     * 把 {@code AgentToolRegistry.describe()} 的输出转成 MCP tools/list 的 tools 数组。
     * <p>
     * 只导出名称、说明与入参 schema，不暴露执行逻辑与任何老人数据。
     */
    public static List<Map<String, Object>> toolList(List<Map<String, Object>> described) {
        List<Map<String, Object>> tools = new ArrayList<>();
        if (described == null) {
            return tools;
        }
        for (Map<String, Object> tool : described) {
            tools.add(toolItem(tool));
        }
        return tools;
    }

    private static Map<String, Object> toolItem(Map<String, Object> tool) {
        boolean mutating = Boolean.TRUE.equals(tool.get("mutating"));

        Map<String, Object> properties = new LinkedHashMap<>();
        Map<String, Object> elderId = new LinkedHashMap<>();
        elderId.put("type", "integer");
        elderId.put("description", "老人 ID。不填时：只绑定一位老人则自动取该老人，绑定多位则报错要求指定");
        properties.put("elderId", elderId);
        // 每个工具自己的参数（天数/日期/药品名/优先级），此前所有工具共用一个空模板
        Object params = tool.get("parameters");
        if (params instanceof Map<?, ?> map) {
            map.forEach((key, value) -> properties.put(String.valueOf(key), value));
        }
        if (!properties.containsKey("query")) {
            Map<String, Object> query = new LinkedHashMap<>();
            query.put("type", "string");
            query.put("description", "检索关键词，仅 knowledge.search 使用");
            properties.put("query", query);
        }

        Map<String, Object> inputSchema = new LinkedHashMap<>();
        inputSchema.put("type", "object");
        inputSchema.put("properties", properties);
        // elderId 也不设为必填：单老人家庭自动推断，减少平台侧编排负担
        inputSchema.put("required", List.of());

        Map<String, Object> annotations = new LinkedHashMap<>();
        annotations.put("title", tool.get("title"));
        annotations.put("readOnlyHint", !mutating);
        annotations.put("destructiveHint", mutating);
        annotations.put("idempotentHint", !mutating);
        // 数据全部来自本系统内部，不访问开放世界
        annotations.put("openWorldHint", false);

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", tool.get("name"));
        item.put("title", tool.get("title"));
        item.put("description", tool.get("title") + "：" + tool.get("description"));
        item.put("inputSchema", inputSchema);
        item.put("annotations", annotations);
        return item;
    }

    public static Map<String, Object> toolsList(Object id, List<Map<String, Object>> described) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tools", toolList(described));
        return result(id, result);
    }

    /**
     * tools/call 的成功/失败结果。
     * <p>
     * MCP 规定工具执行失败仍是 result（带 {@code isError}），只有协议层错误才用 error。
     * 「查不到数据」「权限不足」都属于工具结果，所以这里统一走 isError。
     */
    public static Map<String, Object> toolResult(Object id, String text, boolean isError,
                                                 Map<String, Object> structured) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("type", "text");
        content.put("text", text == null ? "" : text);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(content));
        result.put("isError", isError);
        if (structured != null && !structured.isEmpty()) {
            result.put("structuredContent", structured);
        }
        return result(id, result);
    }

    /** arguments 里是否要求执行写操作 */
    public static boolean confirmRequested(Map<String, Object> arguments) {
        if (arguments == null) {
            return false;
        }
        Object raw = arguments.get(CONFIRM_KEY);
        if (raw == null) {
            return false;
        }
        if (raw instanceof Boolean bool) {
            return bool;
        }
        return "true".equalsIgnoreCase(String.valueOf(raw).trim());
    }

    /**
     * 把工具返回的 {@code {summary, data}} 压成一段给人读的文本。
     * 数字只来自工具结果本身，不在这里补任何推断。
     */
    public static String renderText(Map<String, Object> result) {
        if (result == null || result.isEmpty()) {
            return "工具没有返回内容";
        }
        Object summary = result.get("summary");
        StringBuilder text = new StringBuilder(summary == null ? "" : String.valueOf(summary));
        Object data = result.get("data");
        if (data instanceof Map<?, ?> map && !map.isEmpty()) {
            String detail = map.entrySet().stream()
                    .map(entry -> entry.getKey() + "=" + brief(entry.getValue()))
                    .reduce((left, right) -> left + "，" + right)
                    .orElse("");
            if (!detail.isEmpty()) {
                text.append(text.length() > 0 ? "\n" : "").append(detail);
            }
        }
        return text.toString();
    }

    private static String brief(Object value) {
        String text = value == null ? "" : String.valueOf(value);
        return text.length() > 120 ? text.substring(0, 120) + "…" : text;
    }
}
