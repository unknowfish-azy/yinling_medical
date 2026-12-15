package com.example.ylysh.controller;

import com.example.ylysh.agent.AgentArtsProtocol;
import com.example.ylysh.agent.AgentPrompt;
import com.example.ylysh.agent.AgentToolRegistry;
import com.example.ylysh.agent.McpProtocol;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.AgentArtsBundleService;
import com.example.ylysh.service.AgentArtsClientService;
import com.example.ylysh.service.AgentTrajectoryService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AgentArts 接入管理：智能体卡片、接入状态、MCP 配置与平台侧智能体调用。
 * <p>
 * 面向两类使用者：评审/交付同学在页面上直接拿到可粘贴到 AgentArts 控制台的清单；
 * 运维同学核对「哪些地址、哪些密钥、是不是真的连通」。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/agentarts")
@RequiredArgsConstructor
public class AgentArtsController {

    private final AgentToolRegistry toolRegistry;
    private final AgentArtsClientService agentArtsClientService;
    private final AgentArtsBundleService bundleService;
    private final AgentTrajectoryService trajectoryService;

    /** 平台侧访问本服务的公网地址；留空时按当前请求上下文推断，便于本地联调 */
    @Value("${agentarts.public-base-url:}")
    private String publicBaseUrl;

    /** 平台直连 MCP 时使用的 API Key；与运行时 API Key 分开，便于单独吊销 */
    @Value("${agentarts.mcp.api-key:}")
    private String mcpApiKey;

    @Value("${agentarts.mcp.path:/api/agent/mcp}")
    private String mcpPath;

    /** 智能体卡片：工具直接取自注册表，文档与实现不会漂移 */
    @GetMapping("/manifest")
    public Result<Map<String, Object>> manifest(HttpServletRequest request) {
        return Result.ok(AgentArtsProtocol.agentCard(toolRegistry.describe(),
                AgentPrompt.versionLabel(), endpoints(request)));
    }

    /** 接入状态：运行时端点、MCP、平台客户端三块，一次看全 */
    @GetMapping("/status")
    public Result<Map<String, Object>> status(HttpServletRequest request) {
        String base = baseUrl(request);
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("ping", "GET /ping");
        runtime.put("invocations", "POST /invocations");
        runtime.put("authHeader", "X-AgentArts-Api-Key");
        runtime.put("streaming", "SSE 由 /api/agent/stream 提供；运行时按一次性响应返回");

        Map<String, Object> mcp = new LinkedHashMap<>();
        mcp.put("endpoint", ("POST " + base + mcpPath).trim());
        mcp.put("protocol", McpProtocol.LATEST_PROTOCOL);
        mcp.put("protocols", McpProtocol.SUPPORTED_PROTOCOLS);
        mcp.put("transport", "streamableHttp");
        mcp.put("authConfigured", mcpApiKey != null && !mcpApiKey.isBlank());
        mcp.put("tools", toolRegistry.describe().size());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("agent", McpProtocol.SERVER_NAME);
        body.put("title", McpProtocol.TITLE);
        body.put("promptVersion", AgentPrompt.versionLabel());
        body.put("runtime", runtime);
        body.put("mcp", mcp);
        body.put("client", agentArtsClientService.status());
        return Result.ok(body);
    }

    /**
     * 生成可粘贴到 AgentArts 控制台的自定义 MCP 配置（JSON 编辑模式）。
     * <p>
     * 未配置 API Key 时仍返回配置骨架，但会给出提示：平台侧无鉴权将无法访问本服务。
     */
    @GetMapping("/mcp-config")
    public Result<Map<String, Object>> mcpConfig(HttpServletRequest request) {
        String base = baseUrl(request);
        Map<String, Object> config = AgentArtsProtocol.mcpConfig(base + mcpPath, mcpApiKey);
        boolean authMissing = mcpApiKey == null || mcpApiKey.isBlank();
        if (authMissing) {
            config.put("notice", "未配置 agentarts.mcp.api-key：平台调用 MCP 需要鉴权，请先设置环境变量后重新生成");
        }
        return Result.ok(config);
    }

    /**
     * 导出应用包：agent card + 提示词版本 + 接入地址 + 工具 schema + SHA-256 校验和。
     * 评审可直接下载归档；导入侧用它核对是否被改动。
     */
    @GetMapping("/export")
    public Result<Map<String, Object>> exportBundle(HttpServletRequest request) {
        return Result.ok(bundleService.exportBundle(endpoints(request)));
    }

    /**
     * 校验导入包：只做结构/校验和/工具存在性检查，不落库。
     * 避免「导入一个包就把线上提示词和工具换掉」这种不可控变更。
     */
    @PostMapping("/import")
    public Result<Map<String, Object>> importBundle(@RequestBody(required = false) Map<String, Object> bundle) {
        return Result.ok(bundleService.validate(bundle));
    }

    /**
     * 按会话ID查工具调用轨迹，用于把平台会话与本地决策过程对上。
     * <p>
     * 管理员看全部；其他角色只看自己账号的轨迹，避免通过会话ID探测他人数据。
     */
    @GetMapping("/trace/{sessionId}")
    public Result<Map<String, Object>> trace(@PathVariable String sessionId) {
        Long userId = UserContext.ROLE_ADMIN.equals(UserContext.getRole())
                ? null : UserContext.getUserId();
        List<Map<String, Object>> items = trajectoryService.bySession(sessionId, userId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sessionId", sessionId);
        data.put("count", items.size());
        data.put("items", items);
        if (items.isEmpty()) {
            data.put("note", "该会话暂无轨迹：可能调用发生在轨迹落库之前，或会话ID与运行时传入不一致");
        }
        return Result.ok(data);
    }

    /**
     * 调用平台上已发布的智能体（本服务作为客户端），用于平台编排 + 本地业务混合场景。
     * body: { query, conversationId? }
     */
    @PostMapping("/invoke")
    public Result<Map<String, Object>> invoke(@RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            return Result.fail("请求内容不能为空");
        }
        Object query = body.get("query") == null ? body.get("message") : body.get("query");
        if (query == null || String.valueOf(query).isBlank()) {
            return Result.fail("query 不能为空");
        }
        Object conversation = body.get("conversationId");
        AgentArtsClientService.InvocationResult result = agentArtsClientService.invoke(
                String.valueOf(query), conversation == null ? null : String.valueOf(conversation));
        if (!result.success()) {
            return Result.fail(result.error());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("content", result.content());
        data.put("status", result.status());
        data.put("agent", agentArtsClientService.agentName());
        return Result.ok(data);
    }

    /** 接入地址清单：manifest 与 export 共用，避免两处地址写法不一致 */
    private Map<String, String> endpoints(HttpServletRequest request) {
        String base = baseUrl(request);
        Map<String, String> endpoints = new LinkedHashMap<>();
        endpoints.put("runtimePing", "GET /ping");
        endpoints.put("runtimeInvocations", "POST /invocations");
        endpoints.put("runtimeWebSocket", "WS /ws");
        endpoints.put("mcp", ("POST " + base + mcpPath).trim());
        endpoints.put("chat", "POST /api/agent/chat");
        endpoints.put("evaluation", "GET /api/agent/evaluation");
        return endpoints;
    }

    /**
     * 公网地址优先用配置：容器/网关后面 {@code fromCurrentContextPath()} 拿到的是内网地址，
     * 直接贴到平台控制台会连不通，因此允许显式覆盖。
     */
    private String baseUrl(HttpServletRequest request) {
        if (publicBaseUrl != null && !publicBaseUrl.isBlank()) {
            String value = publicBaseUrl.trim();
            return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        }
        String base = ServletUriComponentsBuilder.fromRequestUri(request)
                .replacePath(null)
                .replaceQuery(null)
                .build()
                .toUriString();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }
}
