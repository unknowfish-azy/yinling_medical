package com.example.ylysh.agent;

import com.example.ylysh.common.MemorySharedStateService;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MCP tools/call 编排测试：权限、写操作确认、失败语义。
 * <p>
 * 这几条是「能被外部调用」之后才会暴露的风险点，所以每条都断言到具体报文。
 */
class McpServerServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long ELDER_ID = 1L;

    private final AgentToolRegistry toolRegistry = mock(AgentToolRegistry.class);
    private final FamilyElderService familyElderService = mock(FamilyElderService.class);
    private final ElderService elderService = mock(ElderService.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final RateLimitService rateLimitService = new RateLimitService(new MemorySharedStateService());

    private McpServerService service;

    @BeforeEach
    void setUp() {
        service = new McpServerService(toolRegistry, familyElderService, elderService,
                auditLogService, rateLimitService);
        UserContext.setUserId(USER_ID);
        UserContext.setRole(UserContext.ROLE_FAMILY);
        Elder elder = new Elder();
        elder.setId(ELDER_ID);
        elder.setName("王秀兰");
        when(elderService.getById(ELDER_ID)).thenReturn(elder);
        when(familyElderService.elderIdsOf(USER_ID)).thenReturn(List.of(ELDER_ID));
        when(familyElderService.canWrite(USER_ID, ELDER_ID)).thenReturn(true);
        when(toolRegistry.describe()).thenReturn(List.of(tool("stats.adherence")));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("通知（无 id）不应产生响应")
    void shouldIgnoreNotification() {
        Map<String, Object> request = Map.of("jsonrpc", "2.0", "method", "notifications/initialized");
        assertNull(service.handle(request));
        assertNull(service.handle(rpc(null, "tools/list", Map.of())));
    }

    @Test
    @DisplayName("initialize 留痕：审计记录客户端、协议版本与协商结果")
    void shouldAuditInitialize() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", "2025-06-18");
        params.put("clientInfo", Map.of("name", "agentarts", "version", "1.0"));

        assertNotNull(service.handle(rpc(1, "initialize", params)));

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditLogService).record(eq("mcp.initialize"), eq("agent"), isNull(), detail.capture(), isNull());
        assertTrue(detail.getValue().contains("agentarts"), "审计里要能看到平台客户端名称");
        assertTrue(detail.getValue().contains("2025-06-18"), "审计里要留协商的协议版本");
    }

    @Test
    @DisplayName("未知工具返回 -32602，并列出可用工具")
    void shouldRejectUnknownTool() {
        when(toolRegistry.find("nope")).thenReturn(Optional.empty());

        Map<String, Object> response = service.handle(call("nope", Map.of()));

        assertEquals(-32602, errorCode(response));
        assertTrue(String.valueOf(errorData(response)).contains("stats.adherence"));
    }

    @Test
    @DisplayName("只读工具：自动注入 elderId 与 elderName，调用后留审计")
    void shouldInjectElderContext() {
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        when(toolRegistry.find("stats.adherence")).thenReturn(Optional.of(
                tool("stats.adherence", false, args -> {
                    seen.set(args);
                    return result("近 14 天应服 28 剂，已服 25 剂");
                })));

        Map<String, Object> response = service.handle(call("stats.adherence", Map.of("days", 14)));

        assertFalse(isError(response));
        assertEquals(ELDER_ID, seen.get().get("elderId"));
        assertEquals("王秀兰", seen.get().get("elderName"), "工具里取不到姓名会退化成字符串 null");
        assertEquals(14, seen.get().get("days"));
        verify(auditLogService).record(eq("mcp.tools_call"), eq("elder"), eq(ELDER_ID),
                anyString(), eq(ELDER_ID));
    }

    @Test
    @DisplayName("写操作没有 confirm=true 时只返回待确认，不执行")
    void shouldNotRunMutatingToolWithoutConfirm() {
        when(toolRegistry.find("workorder.create")).thenReturn(Optional.of(
                tool("workorder.create", true, args -> result("已创建工单"))));

        Map<String, Object> response = service.handle(call("workorder.create", Map.of()));

        assertTrue(isError(response));
        assertTrue(text(response).contains("confirm"), "要告诉调用方怎么才能继续");
    }

    @Test
    @DisplayName("写操作带 confirm=true 才执行，且 confirm 不传给工具实现")
    void shouldRunMutatingToolWithConfirm() {
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        when(toolRegistry.find("workorder.create")).thenReturn(Optional.of(
                tool("workorder.create", true, args -> {
                    seen.set(args);
                    return result("已创建工单 WO-1");
                })));

        Map<String, Object> response = service.handle(
                call("workorder.create", Map.of("confirm", true, "reason", "连续漏服")));

        assertFalse(isError(response));
        assertTrue(text(response).contains("WO-1"));
        assertFalse(seen.get().containsKey("confirm"), "confirm 是协议字段，不是业务参数");
    }

    @Test
    @DisplayName("confirm=true 但当前账号对老人无写权限时拒绝执行，不把 confirm 当授权")
    void shouldRejectMutatingToolWithoutWritePermission() {
        when(familyElderService.canWrite(USER_ID, ELDER_ID)).thenReturn(false);
        when(toolRegistry.find("workorder.create")).thenReturn(Optional.of(
                tool("workorder.create", true, args -> result("不该执行"))));

        Map<String, Object> response = service.handle(
                call("workorder.create", Map.of("confirm", true, "reason", "连续漏服")));

        assertTrue(isError(response), "无写权限即使 confirm=true 也必须拒绝");
        assertTrue(text(response).contains("写权限"), "错误信息要说明是写权限不足");
        verify(auditLogService).record(eq("mcp.tools_call.denied"), eq("elder"), eq(ELDER_ID),
                anyString(), eq(ELDER_ID));
    }

    @Test
    @DisplayName("未绑定的老人一律拒绝，并单独记一条越权审计")
    void shouldRejectUnboundElder() {
        when(toolRegistry.find("stats.adherence")).thenReturn(Optional.of(
                tool("stats.adherence", false, args -> result("不该执行"))));

        Map<String, Object> response = service.handle(call("stats.adherence", Map.of("elderId", 99)));

        assertTrue(isError(response));
        assertTrue(text(response).contains("无权访问"));
        verify(auditLogService).record(eq("mcp.tools_call.denied"), eq("elder"), eq(99L),
                anyString(), eq(99L));
    }

    @Test
    @DisplayName("绑定多位老人且未指定 elderId 时报错，不能替用户猜一个")
    void shouldAskForElderWhenAmbiguous() {
        when(familyElderService.elderIdsOf(USER_ID)).thenReturn(List.of(1L, 2L));
        when(toolRegistry.find("stats.adherence")).thenReturn(Optional.of(
                tool("stats.adherence", false, args -> result("不该执行"))));

        Map<String, Object> response = service.handle(call("stats.adherence", Map.of()));

        assertTrue(isError(response));
        assertTrue(text(response).contains("elderId"));
    }

    @Test
    @DisplayName("工具抛异常时返回 isError 结果而不是协议错误，平台才能把原因转述给用户")
    void shouldReturnToolErrorOnFailure() {
        when(toolRegistry.find("stats.adherence")).thenReturn(Optional.of(
                tool("stats.adherence", false, args -> {
                    throw new IllegalStateException("数据库连接超时");
                })));

        Map<String, Object> response = service.handle(call("stats.adherence", Map.of()));

        assertNull(errorCode(response), "执行失败不是协议错误");
        assertTrue(isError(response));
        assertTrue(text(response).contains("数据库连接超时"));
    }

    @Test
    @DisplayName("批量请求逐条响应，通知项被跳过")
    void shouldHandleBatch() {
        when(toolRegistry.find("stats.adherence")).thenReturn(Optional.of(
                tool("stats.adherence", false, args -> result("近 7 天应服 14 剂"))));

        List<Map<String, Object>> responses = service.handleBatch(List.of(
                rpc("1", "initialize", Map.of("protocolVersion", "2025-06-18")),
                Map.of("jsonrpc", "2.0", "method", "notifications/initialized"),
                call("stats.adherence", Map.of()),
                rpc("2", "nope/method", Map.of())));

        assertEquals(3, responses.size());
        assertEquals("1", responses.get(0).get("id"));
        assertTrue(text(responses.get(1)).contains("14 剂"));
        assertEquals(-32601, errorCode(responses.get(2)));
    }

    @Test
    @DisplayName("不支持的方法返回 -32601，并说明提供了哪些方法")
    void shouldRejectUnknownMethod() {
        Map<String, Object> response = service.handle(rpc("9", "resources/list", Map.of()));

        assertEquals(-32601, errorCode(response));
        assertTrue(String.valueOf(errorMessage(response)).contains("tools/call"));
    }

    // ------------------------------------------------------------------
    // 构造与断言辅助
    // ------------------------------------------------------------------

    private static Map<String, Object> tool(String name) {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("title", "依从率统计");
        tool.put("description", "近 N 天按时服药比例");
        tool.put("mutating", false);
        tool.put("parameters", Map.of());
        return tool;
    }

    private static AgentTool tool(String name, boolean mutating,
                                  java.util.function.Function<Map<String, Object>, Map<String, Object>> handler) {
        return new AgentTool(name, "依从率统计", "近 N 天按时服药比例", mutating, Map.of(), handler);
    }

    private static Map<String, Object> result(String summary) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("data", Map.of("summary", summary));
        return result;
    }

    private static Map<String, Object> call(String name, Map<String, Object> arguments) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", name);
        params.put("arguments", arguments);
        return rpc("call-1", "tools/call", params);
    }

    private static Map<String, Object> rpc(Object id, String method, Map<String, Object> params) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("jsonrpc", "2.0");
        if (id != null) {
            request.put("id", id);
        }
        request.put("method", method);
        request.put("params", params);
        return request;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> resultOf(Map<String, Object> response) {
        return (Map<String, Object>) response.get("result");
    }

    private static boolean isError(Map<String, Object> response) {
        return Boolean.TRUE.equals(resultOf(response).get("isError"));
    }

    @SuppressWarnings("unchecked")
    private static String text(Map<String, Object> response) {
        List<Map<String, Object>> content =
                (List<Map<String, Object>>) resultOf(response).get("content");
        return content.isEmpty() ? "" : String.valueOf(content.get(0).get("text"));
    }

    @SuppressWarnings("unchecked")
    private static Integer errorCode(Map<String, Object> response) {
        Object error = response.get("error");
        return error instanceof Map<?, ?> map ? (Integer) map.get("code") : null;
    }

    @SuppressWarnings("unchecked")
    private static Object errorData(Map<String, Object> response) {
        Object error = response.get("error");
        return error instanceof Map<?, ?> map ? map.get("data") : null;
    }

    @SuppressWarnings("unchecked")
    private static Object errorMessage(Map<String, Object> response) {
        Object error = response.get("error");
        return error instanceof Map<?, ?> map ? map.get("message") : null;
    }
}
