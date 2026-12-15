package com.example.ylysh.agent;

import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * MCP Server 编排层：把 JSON-RPC 请求落到 {@link AgentToolRegistry} 上。
 * <p>
 * 与智能体内部走 Function Calling 的区别只有三处，必须显式处理，否则「能被调用」等于「能被越权调用」：
 * <ol>
 *   <li><b>数据范围</b>：elderId 只允许是当前账号已绑定的老人，不信任调用方传的任何身份。</li>
 *   <li><b>写操作</b>：没有 UI 可以做二次确认，因此要求 arguments 里带 {@code confirm=true}，
 *       否则只返回待确认说明、不落库。</li>
 *   <li><b>审计</b>：每次调用都留痕（工具名、老人、耗时、成败），越权尝试单独记一条。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class McpServerService {

    private static final int MAX_CALLS_PER_MINUTE = 120;

    private final AgentToolRegistry toolRegistry;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final AuditLogService auditLogService;
    private final RateLimitService rateLimitService;

    /**
     * 处理单个 JSON-RPC 请求。返回 null 表示这是通知，不需要响应。
     */
    public Map<String, Object> handle(Map<String, Object> request) {
        if (request == null) {
            return McpProtocol.error(null, McpProtocol.INVALID_REQUEST, "请求体不能为空");
        }
        Object id = request.get("id");
        Object method = request.get("method");
        if (method == null || String.valueOf(method).isBlank()) {
            if (id == null) {
                return null;
            }
            return McpProtocol.error(id, McpProtocol.INVALID_REQUEST, "缺少 method 字段");
        }
        Object rawParams = request.get("params");
        Map<String, Object> params = rawParams instanceof Map<?, ?> map ? castMap(map) : Map.of();
        String name = String.valueOf(method);

        // 通知没有 id，处理完直接返回 null，不构造 response
        if (name.startsWith("notifications/")) {
            return null;
        }

        switch (name) {
            case "initialize":
                if (id == null) {
                    return null;
                }
                Map<String, Object> initialized = McpProtocol.initialize(id, params);
                recordInitialize(params);
                return initialized;
            case "ping":
                return id == null ? null : McpProtocol.ping(id);
            case "tools/list":
                return id == null ? null : McpProtocol.toolsList(id, toolRegistry.describe());
            case "tools/call":
                return id == null ? null : callTool(id, params);
            default:
                return id == null ? null
                        : McpProtocol.error(id, McpProtocol.METHOD_NOT_FOUND,
                        "不支持的方法：" + name + "；本服务只提供 initialize / ping / tools/list / tools/call");
        }
    }

    /**
     * 批量请求：逐条处理，通知项不产生响应；全部是通知时返回空列表（HTTP 202）。
     */
    public List<Map<String, Object>> handleBatch(List<?> requests) {
        List<Map<String, Object>> responses = new ArrayList<>();
        if (requests == null) {
            return responses;
        }
        for (Object item : requests) {
            if (!(item instanceof Map<?, ?> map)) {
                responses.add(McpProtocol.error(null, McpProtocol.INVALID_REQUEST, "批量请求的元素必须是对象"));
                continue;
            }
            Map<String, Object> response = handle(castMap(map));
            if (response != null) {
                responses.add(response);
            }
        }
        return responses;
    }

    // ------------------------------------------------------------------
    // tools/call
    // ------------------------------------------------------------------

    private Map<String, Object> callTool(Object id, Map<String, Object> params) {
        Object rawName = params.get("name");
        String toolName = rawName == null ? "" : String.valueOf(rawName).trim();
        if (toolName.isEmpty()) {
            return McpProtocol.error(id, McpProtocol.INVALID_PARAMS, "tools/call 缺少 name");
        }
        Optional<AgentTool> found = toolRegistry.find(toolName);
        if (found.isEmpty()) {
            return McpProtocol.error(id, McpProtocol.INVALID_PARAMS,
                    "未知工具：" + toolName, Map.of("available", toolNames()));
        }
        AgentTool tool = found.get();

        if (!rateLimitService.tryAcquire("mcp:call:" + UserContext.getUserId(), MAX_CALLS_PER_MINUTE, 60_000L)) {
            return McpProtocol.toolResult(id, "调用过于频繁，请稍后再试", true,
                    Map.of("error", "rate_limited"));
        }

        Map<String, Object> arguments = new LinkedHashMap<>();
        Object rawArgs = params.get("arguments");
        if (rawArgs instanceof Map<?, ?> map) {
            arguments.putAll(castMap(map));
        }

        // 写操作必须显式确认；确认标记不传给工具实现，避免被误当成业务参数
        boolean confirmed = McpProtocol.confirmRequested(arguments);
        arguments.remove(McpProtocol.CONFIRM_KEY);
        if (tool.mutating() && !confirmed) {
            return McpProtocol.toolResult(id,
                    "「" + tool.title() + "」会写入真实数据，MCP 调用方无法做人工二次确认。"
                            + "确认要执行时，请在 arguments 中加 \"confirm\": true 后重试。",
                    true,
                    Map.of("status", "pending_confirmation", "tool", tool.name(), "mutating", true));
        }

        ElderScope scope = resolveElder(arguments);
        if (scope.error() != null) {
            return McpProtocol.toolResult(id, scope.error(), true,
                    Map.of("error", "elder_scope_unavailable", "tool", tool.name()));
        }
        Long elderId = scope.elderId();
        arguments.put("elderId", elderId);

        // 写权限判定必须在这里做一次：confirm=true 只代表调用方确认了意图，
        // 不代表当前账号对老人有写权限。复用主链路 writeAllowed→canWrite 机制。
        if (tool.mutating() && !writeAllowed(elderId)) {
            auditLogService.record("mcp.tools_call.denied", "elder", elderId,
                    "MCP 写操作被拒：当前账号对该老人无写权限，tool=" + tool.name()
                            + "（confirm=" + confirmed + "）", elderId);
            return McpProtocol.toolResult(id,
                    "「" + tool.title() + "」会写入真实数据，但当前账号对该老人只有查看权限；"
                            + "请让有写权限的家属或社区端发起。",
                    true,
                    Map.of("error", "write_permission_denied", "tool", tool.name(),
                            "mutating", true));
        }

        Elder elder = elderService.getById(elderId);
        if (elder == null) {
            return McpProtocol.toolResult(id, "老人档案不存在", true, Map.of("error", "elder_not_found"));
        }
        // 工具实现里 elderName 缺失时会退化成字符串 "null"，这里统一补齐
        arguments.put("elderName", elder.getName());

        long start = System.currentTimeMillis();
        try {
            Map<String, Object> result = tool.handler().apply(arguments);
            long cost = System.currentTimeMillis() - start;
            Map<String, Object> structured = new LinkedHashMap<>();
            if (result != null) {
                structured.put("summary", result.get("summary"));
                structured.put("data", result.get("data"));
            }
            auditLogService.record("mcp.tools_call", "elder", elderId,
                    "MCP 调用工具：" + tool.name() + "（" + tool.title() + "），耗时 " + cost
                            + " ms；版本：" + AgentPrompt.versionLabel(), elderId);
            return McpProtocol.toolResult(id, McpProtocol.renderText(result), false, structured);
        } catch (Exception e) {
            long cost = System.currentTimeMillis() - start;
            log.warn("MCP 工具执行失败，tool={}，elderId={}，耗时 {} ms，原因：{}",
                    tool.name(), elderId, cost, e.getMessage());
            auditLogService.record("mcp.tools_call", "elder", elderId,
                    "MCP 调用工具失败：" + tool.name() + "，原因：" + e.getMessage(), elderId);
            // 执行失败是工具结果而不是协议错误，平台侧才能把这句话转述给用户
            return McpProtocol.toolResult(id, "工具执行失败：" + e.getMessage(), true,
                    Map.of("error", "tool_failed", "tool", tool.name()));
        }
    }

    /** elderId 解析结果：要么拿到允许访问的老人，要么带一条能被直接展示的原因 */
    private record ElderScope(Long elderId, String error) {
    }

    private ElderScope resolveElder(Map<String, Object> arguments) {
        List<Long> allowed = familyElderService.elderIdsOf(UserContext.getUserId());
        Object raw = arguments.get("elderId");
        if (raw == null || String.valueOf(raw).isBlank()) {
            if (allowed.size() == 1) {
                return new ElderScope(allowed.get(0), null);
            }
            if (allowed.isEmpty()) {
                return new ElderScope(null, "当前账号还没有绑定老人，请先在「老人绑定」中添加后再调用");
            }
            return new ElderScope(null,
                    "当前账号绑定了 " + allowed.size() + " 位老人，请在 arguments.elderId 中指定要查哪一位");
        }
        Long elderId;
        try {
            elderId = Long.valueOf(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return new ElderScope(null, "elderId 必须是整数");
        }
        if (!allowed.contains(elderId)) {
            auditLogService.record("mcp.tools_call.denied", "elder", elderId,
                    "MCP 越权访问未绑定老人，已拒绝", elderId);
            return new ElderScope(null, "无权访问该老人的数据");
        }
        return new ElderScope(elderId, null);
    }

    /**
     * 写权限判定，与主链路 {@code CareAgentService.writeAllowed} 保持一致：
     * 只有家属角色才可能被降级为「只读」，其余角色沿用既有能力。
     */
    private boolean writeAllowed(Long elderId) {
        if (elderId == null || !UserContext.ROLE_FAMILY.equals(UserContext.getRole())) {
            return true;
        }
        return familyElderService.canWrite(UserContext.getUserId(), elderId);
    }

    private List<String> toolNames() {
        return toolRegistry.describe().stream()
                .map(tool -> String.valueOf(tool.get("name")))
                .toList();
    }

    /**
     * 握手留痕：每次 initialize 记一条审计。
     * <p>
     * 这是「平台确实连过本服务」的服务端证据：即使调用方没有截图，
     * 审计表里也能查到客户端名称、协议版本与时间。
     * 记录失败不影响握手本身，避免因为审计表写不进去把平台挡在门外。
     */
    private void recordInitialize(Map<String, Object> params) {
        try {
            Object client = params == null ? null : params.get("clientInfo");
            String clientName = "unknown";
            String clientVersion = "";
            if (client instanceof Map<?, ?> map) {
                clientName = String.valueOf(map.get("name"));
                Object version = map.get("version");
                clientVersion = version == null ? "" : String.valueOf(version);
            }
            Object requested = params == null ? null : params.get("protocolVersion");
            auditLogService.record("mcp.initialize", "agent", null,
                    "MCP 握手：client=" + clientName + (clientVersion.isBlank() ? "" : "/" + clientVersion)
                            + "，requestedProtocol=" + requested
                            + "，negotiated=" + McpProtocol.negotiate(requested)
                            + "，server=" + McpProtocol.SERVER_NAME, null);
        } catch (Exception e) {
            log.debug("MCP 握手审计写入失败，不影响握手：{}", e.getMessage());
        }
    }

    private static Map<String, Object> castMap(Map<?, ?> map) {
        Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach((key, value) -> copy.put(String.valueOf(key), value));
        return copy;
    }
}
