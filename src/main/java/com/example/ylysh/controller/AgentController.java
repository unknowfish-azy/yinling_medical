package com.example.ylysh.controller;

import com.example.ylysh.agent.CareAgentService;
import com.example.ylysh.common.Result;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.ProactiveCareService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 家属端 AI 照护助手。
 * <p>
 * 身份与数据范围由 {@code AuthInterceptor} 与业务层双重校验：
 * 只能访问当前家属绑定老人的数据，写操作必须二次确认。
 */
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentController {

    private final CareAgentService careAgentService;
    private final ProactiveCareService proactiveCareService;
    private final LlmClientService llmClientService;

    /**
     * 一次照护问答。
     * body: { message, elderId?, confirmAction?, sessionId? }
     */
    @PostMapping("/chat")
    public Result<Map<String, Object>> chat(@RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            return Result.fail("请求内容不能为空");
        }
        String message = body.get("message") == null ? "" : String.valueOf(body.get("message"));
        Long elderId = toLong(body.get("elderId"));
        boolean confirmAction = Boolean.TRUE.equals(body.get("confirmAction"))
                || "true".equalsIgnoreCase(String.valueOf(body.get("confirmAction")));
        String sessionId = normalizeSessionId(body.get("sessionId"));
        try {
            return Result.ok(careAgentService.chat(message, elderId, confirmAction, sessionId));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 智能体当前可用工具，供前端展示能力边界 */
    @GetMapping("/tools")
    public Result<List<Map<String, Object>>> tools() {
        return Result.ok(careAgentService.tools());
    }

    /** 大模型接入状态：供应商、模型、调用次数、成功率与最近一次错误 */
    @GetMapping("/llm/status")
    public Result<Map<String, Object>> llmStatus() {
        return Result.ok(llmClientService.status());
    }

    /** 一键检测大模型接入：发送最小请求并返回真实耗时与回复片段 */
    @PostMapping("/llm/test")
    public Result<Map<String, Object>> llmTest() {
        return Result.ok(llmClientService.test());
    }

    /** 家属端巡检预警列表 */
    @GetMapping("/alerts")
    public Result<List<Map<String, Object>>> alerts() {
        return Result.ok(proactiveCareService.listForFamily());
    }

    /** 立即巡检：只扫描当前家属绑定的老人，便于演示与日常主动检查 */
    @PostMapping("/alerts/scan")
    public Result<Map<String, Object>> scan() {
        return Result.ok(proactiveCareService.scanForFamily());
    }

    /** 确认预警并转社区工单 */
    @PostMapping("/alerts/{id}/confirm")
    public Result<Map<String, Object>> confirmAlert(@PathVariable Long id) {
        try {
            return Result.ok(proactiveCareService.confirm(id));
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 忽略预警 */
    @PostMapping("/alerts/{id}/dismiss")
    public Result<Void> dismissAlert(@PathVariable Long id) {
        try {
            proactiveCareService.dismiss(id);
            return Result.ok();
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    private String normalizeSessionId(Object value) {
        String sessionId = value == null ? "" : String.valueOf(value).trim();
        if (sessionId.isBlank() || sessionId.length() > 64) {
            return UUID.randomUUID().toString();
        }
        return sessionId;
    }

    private Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
