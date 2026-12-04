package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MCP 报文契约测试：版本协商、能力声明、工具 schema、结果包装。
 * 这些字段一旦写错，平台侧会直接连不上，所以逐字段断言。
 */
class McpProtocolTest {

    @Test
    @DisplayName("initialize 应回显受支持的版本，不认识时回落到最新版")
    void shouldNegotiateProtocolVersion() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", "2024-11-05");
        params.put("capabilities", Map.of());
        params.put("clientInfo", Map.of("name", "agentarts"));

        Map<String, Object> response = McpProtocol.initialize("1", params);
        assertEquals("2.0", response.get("jsonrpc"));
        assertEquals("1", response.get("id"));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        assertEquals("2024-11-05", result.get("protocolVersion"), "受支持的版本应原样回显");

        @SuppressWarnings("unchecked")
        Map<String, Object> capabilities = (Map<String, Object>) result.get("capabilities");
        assertTrue(capabilities.containsKey("tools"), "本服务只声明 tools 能力");
        assertFalse(capabilities.containsKey("resources"), "没有 resources 就不要声明");

        @SuppressWarnings("unchecked")
        Map<String, Object> serverInfo = (Map<String, Object>) result.get("serverInfo");
        assertEquals(McpProtocol.SERVER_NAME, serverInfo.get("name"));
        assertNotNull(result.get("instructions"), "instructions 要写清 elderId 与 confirm 的约束");
        assertTrue(String.valueOf(result.get("instructions")).contains("confirm"));
    }

    @Test
    @DisplayName("未知协议版本回落最新版，而不是报错断开")
    void shouldFallbackToLatestProtocol() {
        assertEquals(McpProtocol.LATEST_PROTOCOL, McpProtocol.negotiate("1999-01-01"));
        assertEquals(McpProtocol.LATEST_PROTOCOL, McpProtocol.negotiate(null));
        assertEquals("2025-03-26", McpProtocol.negotiate("2025-03-26"));
    }

    @Test
    @DisplayName("工具清单应带完整 inputSchema 与只读标注，且不泄露执行逻辑")
    void shouldExportToolSchema() {
        Map<String, Object> parameters = new LinkedHashMap<>();
        Map<String, Object> days = new LinkedHashMap<>();
        days.put("type", "integer");
        days.put("description", "统计天数");
        parameters.put("days", days);

        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", "stats.adherence");
        tool.put("title", "依从率统计");
        tool.put("description", "近 N 天按时服药比例");
        tool.put("mutating", false);
        tool.put("parameters", parameters);

        List<Map<String, Object>> tools = McpProtocol.toolList(List.of(tool));
        assertEquals(1, tools.size());
        Map<String, Object> item = tools.get(0);
        assertEquals("stats.adherence", item.get("name"));

        @SuppressWarnings("unchecked")
        Map<String, Object> schema = (Map<String, Object>) item.get("inputSchema");
        assertEquals("object", schema.get("type"));
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        assertTrue(properties.containsKey("elderId"), "elderId 由服务端校验，但 schema 里要声明");
        assertTrue(properties.containsKey("days"), "工具自己的参数不能丢");
        assertTrue(properties.containsKey("query"), "检索类工具统一有 query 兜底");

        @SuppressWarnings("unchecked")
        Map<String, Object> annotations = (Map<String, Object>) item.get("annotations");
        assertEquals(true, annotations.get("readOnlyHint"));
        assertEquals(false, annotations.get("destructiveHint"));
        assertFalse(item.containsKey("handler"), "不能把执行函数序列化出去");
    }

    @Test
    @DisplayName("写操作工具应标注 destructiveHint")
    void shouldMarkMutatingTool() {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", "workorder.create");
        tool.put("title", "转社区工单");
        tool.put("description", "创建工单");
        tool.put("mutating", true);
        tool.put("parameters", Map.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> annotations =
                (Map<String, Object>) McpProtocol.toolList(List.of(tool)).get(0).get("annotations");
        assertEquals(false, annotations.get("readOnlyHint"));
        assertEquals(true, annotations.get("destructiveHint"));
    }

    @Test
    @DisplayName("工具结果应包装成 content 数组 + isError，并保留结构化字段")
    void shouldWrapToolResult() {
        Map<String, Object> response = McpProtocol.toolResult("2",
                "近 14 天应服 28 剂，已服 25 剂", false,
                Map.of("summary", "近 14 天应服 28 剂"));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        assertEquals(false, result.get("isError"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        assertEquals(1, content.size());
        assertEquals("text", content.get(0).get("type"));
        assertTrue(String.valueOf(content.get(0).get("text")).contains("28 剂"));
        assertNotNull(result.get("structuredContent"), "平台侧做二次编排时需要结构化字段");
    }

    @Test
    @DisplayName("confirm 只认显式 true，字符串 false 不能放行")
    void shouldParseConfirmFlag() {
        assertTrue(McpProtocol.confirmRequested(Map.of("confirm", true)));
        assertTrue(McpProtocol.confirmRequested(Map.of("confirm", "true")));
        assertFalse(McpProtocol.confirmRequested(Map.of("confirm", false)));
        assertFalse(McpProtocol.confirmRequested(Map.of("confirm", "false")));
        assertFalse(McpProtocol.confirmRequested(Map.of()));
        assertFalse(McpProtocol.confirmRequested(null));
    }

    @Test
    @DisplayName("文本渲染只拼工具给的内容，不补推断")
    void shouldRenderSummaryWithData() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", "今天 3 顿，已服 2 顿");
        result.put("data", Map.of("due", 3, "taken", 2));

        String text = McpProtocol.renderText(result);
        assertTrue(text.startsWith("今天 3 顿，已服 2 顿"));
        assertTrue(text.contains("due=3"));
        assertEquals("工具没有返回内容", McpProtocol.renderText(null));
    }
}
