package com.example.ylysh.agent;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.LlmClientService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 业务照护智能体：把"老人档案 / 用药计划 / 依从率 / 预警 / 风险 / 呼救 / 转工单"
 * 串成一条可解释、可执行的链路。
 * <p>
 * 编排策略（双通道）：
 * <ol>
 *   <li>配置了华为云 ModelArts Studio 等大模型时，优先走 Function Calling：
 *       由模型自主选择工具，工具返回真实数据后再生成答复；</li>
 *   <li>大模型未配置、超时或返回异常时，自动降级为本地规则引擎，
 *       保证断网、场馆网络异常等场景下仍可完整演示。</li>
 * </ol>
 * 写操作（转社区工单）不会自动执行，必须由用户二次确认。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CareAgentService {

    /** 单条提问长度上限 */
    private static final int MESSAGE_MAX_LENGTH = 500;
    /** 单轮最多执行的工具数，防止模型反复调用拖慢响应 */
    private static final int MAX_TOOL_CALLS = 4;

    private static final String SYSTEM_PROMPT = """
            你是社区居家养老的用药照护智能体，服务于老人家属。
            规则：
            1. 涉及老人具体情况（档案、用药、依从率、预警、风险、呼救）时，必须先调用工具获取真实数据，严禁编造数字或结论。
            2. 写操作工具（转社区工单）不得自行执行，调用后由用户二次确认。
            3. 回答控制在 120 字以内，先给结论，再给一条可执行建议。
            4. 结合历史对话理解"她/他/这位老人"等代称。
            5. 健康科普类问题优先调用知识库工具，并在回答中说明建议遵医嘱。
            """;

    private static final List<String> SUGGESTIONS = List.of(
            "王秀兰最近用药情况怎么样？",
            "帮我评估一下她未来 24 小时的漏服风险",
            "她最近有没有异常或者不舒服的表达？",
            "现在有没有未处理的紧急呼救？",
            "帮我把她转给社区重点关注"
    );

    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final AgentToolRegistry toolRegistry;
    private final AuditLogService auditLogService;
    private final AgentMemoryStore memoryStore;
    private final LlmClientService llmClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 处理一次照护问答。
     *
     * @param message       用户问题
     * @param elderId       目标老人，可为空（沿用上次会话的老人，否则取第一个绑定的老人）
     * @param confirmAction 是否确认执行写操作
     * @param sessionId     会话ID，用于多轮记忆
     */
    public Map<String, Object> chat(String message, Long elderId, boolean confirmAction, String sessionId) {
        long start = System.currentTimeMillis();
        String question = normalize(message);
        if (question.isBlank()) {
            throw new IllegalArgumentException("请输入想了解的内容");
        }

        String sessionKey = UserContext.getUserId() + ":" + sessionId;
        AgentMemoryStore.Session memory = memoryStore.get(sessionKey);

        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderIds.isEmpty()) {
            throw new IllegalStateException("当前账号还没有绑定老人，请先在「老人绑定」中添加");
        }
        Long resolvedId = elderId;
        if (resolvedId == null && memory != null && elderIds.contains(memory.getLastElderId())) {
            resolvedId = memory.getLastElderId();
        }
        Long targetId = resolvedId == null ? elderIds.get(0) : resolvedId;
        if (!elderIds.contains(targetId)) {
            auditLogService.record("agent.chat.denied", "elder", targetId,
                    "越权访问未绑定老人的照护数据", targetId);
            throw new IllegalStateException("无权访问该老人的数据");
        }

        Elder elder = elderService.getById(targetId);
        if (elder == null) {
            throw new IllegalStateException("老人档案不存在");
        }

        List<Map<String, Object>> steps = new ArrayList<>();
        List<Map<String, Object>> results = new ArrayList<>();
        List<String> executedTools = new ArrayList<>();
        Map<String, Object> pendingAction = null;
        String reply = null;
        String provider = "本地规则引擎";

        // 通道一：大模型 Function Calling（华为云 ModelArts Studio 等）
        if (llmClient.isAvailable()) {
            AgentRun run = runWithTools(question, memory, elder, targetId, confirmAction);
            if (run != null && run.reply() != null && !run.reply().isBlank()) {
                reply = run.reply();
                steps.addAll(run.steps());
                results.addAll(run.results());
                pendingAction = run.pendingAction();
                executedTools.addAll(run.tools());
                provider = llmClient.providerLabel() + " · Function Calling";
            }
        }

        // 通道二：本地规则引擎兜底
        if (reply == null || reply.isBlank()) {
            for (String toolName : plan(question, memory)) {
                AgentTool tool = toolRegistry.find(toolName).orElse(null);
                if (tool == null) {
                    continue;
                }
                // 写操作先征求确认，不自动执行
                if (tool.mutating() && !confirmAction) {
                    pendingAction = pendingAction(tool, elder);
                    continue;
                }
                Map<String, Object> context = new LinkedHashMap<>();
                context.put("elderId", targetId);
                context.put("elderName", elder.getName());
                context.put("query", question);
                results.add(run(tool, context, steps));
                executedTools.add(tool.name());
            }
            reply = compose(results, elder, pendingAction);
            if (llmClient.isAvailable() && !results.isEmpty()) {
                String polished = polish(question, results, memory);
                if (polished != null && !polished.isBlank()) {
                    reply = polished;
                    provider = llmClient.providerLabel() + " · 结果润色";
                }
            }
        }

        AgentMemoryStore.Session session = memoryStore.remember(sessionKey, targetId,
                executedTools, question, reply);

        auditLogService.record("agent.chat", "elder", targetId,
                "智能体问答：" + abbreviate(question) + "；调用工具：" + toolNames(results)
                        + "；通道：" + provider,
                targetId);

        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> elderVo = new LinkedHashMap<>();
        elderVo.put("id", targetId);
        elderVo.put("name", elder.getName());
        elderVo.put("age", elder.getAge());
        data.put("reply", reply);
        data.put("provider", provider);
        data.put("llmConfigured", llmClient.isAvailable());
        data.put("llmProvider", llmClient.providerLabel());
        data.put("elder", elderVo);
        data.put("steps", steps);
        data.put("pendingAction", pendingAction);
        data.put("suggestions", SUGGESTIONS);
        data.put("sessionId", sessionId);
        data.put("memoryRounds", session.getRounds());
        data.put("latencyMs", System.currentTimeMillis() - start);
        return data;
    }

    /** 工具清单，供前端展示智能体能力边界 */
    public List<Map<String, Object>> tools() {
        return toolRegistry.describe();
    }

    // ------------------------------------------------------------------
    // 大模型 Function Calling 编排
    // ------------------------------------------------------------------

    /**
     * 让大模型自主选择工具并生成答复。
     * 返回 null 表示模型未调用任何工具，交由规则引擎处理，避免无依据的"空谈"。
     */
    private AgentRun runWithTools(String question, AgentMemoryStore.Session memory, Elder elder,
                                  Long targetId, boolean confirmAction) {
        try {
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(message("system", SYSTEM_PROMPT));
            if (memory != null) {
                for (AgentMemoryStore.Turn turn : memory.getHistory()) {
                    messages.add(message("user", turn.question()));
                    messages.add(message("assistant", turn.answer()));
                }
            }
            messages.add(message("user", question));

            LlmClientService.ChatResult first = llmClient.chat(messages, toolSchemas(), 0.2);
            if (first.toolCalls().isEmpty()) {
                return null;
            }

            List<Map<String, Object>> assistantCalls = new ArrayList<>();
            for (LlmClientService.ToolCall call : first.toolCalls()) {
                Map<String, Object> function = new LinkedHashMap<>();
                function.put("name", call.name());
                function.put("arguments", call.arguments());
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", call.id());
                item.put("type", "function");
                item.put("function", function);
                assistantCalls.add(item);
            }
            Map<String, Object> assistant = new LinkedHashMap<>();
            assistant.put("role", "assistant");
            assistant.put("content", first.content());
            assistant.put("tool_calls", assistantCalls);
            messages.add(assistant);

            List<Map<String, Object>> steps = new ArrayList<>();
            List<Map<String, Object>> results = new ArrayList<>();
            List<String> executed = new ArrayList<>();
            Map<String, Object> pending = null;
            int executedCount = 0;

            for (LlmClientService.ToolCall call : first.toolCalls()) {
                if (executedCount >= MAX_TOOL_CALLS) {
                    break;
                }
                Map<String, Object> args = parseArguments(call.arguments(), question, targetId);
                AgentTool tool = toolRegistry.find(call.name()).orElse(null);
                String toolContent;
                if (tool == null) {
                    toolContent = "{\"error\":\"未知工具\"}";
                } else if (tool.mutating() && !confirmAction) {
                    pending = pendingAction(tool, elder);
                    toolContent = "{\"status\":\"pending_confirmation\",\"summary\":\"写操作需要用户二次确认后执行\"}";
                } else {
                    Map<String, Object> result = run(tool, args, steps);
                    results.add(result);
                    executed.add(tool.name());
                    executedCount++;
                    toolContent = objectMapper.writeValueAsString(result);
                }
                messages.add(toolMessage(call.id(), toolContent));
            }

            if (results.isEmpty() && pending == null) {
                return null;
            }

            String content;
            try {
                LlmClientService.ChatResult second = llmClient.chat(messages, List.of(), 0.3);
                content = second.content();
            } catch (Exception e) {
                log.warn("大模型总结阶段失败，使用模板兜底：{}", e.getMessage());
                content = null;
            }
            if (content == null || content.isBlank()) {
                content = compose(results, elder, pending);
            }
            return new AgentRun(content, steps, results, pending, executed);
        } catch (Exception e) {
            log.warn("大模型 Function Calling 失败，降级规则引擎：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 把工具注册表转换为 OpenAI 兼容的 tools 定义。
     */
    private List<Map<String, Object>> toolSchemas() {
        List<Map<String, Object>> schemas = new ArrayList<>();
        for (AgentTool tool : toolRegistry.all()) {
            Map<String, Object> properties = new LinkedHashMap<>();
            Map<String, Object> elderId = new LinkedHashMap<>();
            elderId.put("type", "integer");
            elderId.put("description", "老人ID，由系统自动填充");
            properties.put("elderId", elderId);
            Map<String, Object> query = new LinkedHashMap<>();
            query.put("type", "string");
            query.put("description", "知识库检索关键词；仅 knowledge.search 使用，未填时使用用户原问题");
            properties.put("query", query);

            Map<String, Object> parameters = new LinkedHashMap<>();
            parameters.put("type", "object");
            parameters.put("properties", properties);
            parameters.put("required", List.of());

            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", tool.name());
            function.put("description", tool.title() + "：" + tool.description());
            function.put("parameters", parameters);

            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "function");
            schema.put("function", function);
            schemas.add(schema);
        }
        return schemas;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArguments(String arguments, String question, Long targetId) {
        Map<String, Object> args = new LinkedHashMap<>();
        try {
            if (arguments != null && !arguments.isBlank()) {
                Object parsed = objectMapper.readValue(arguments, Object.class);
                if (parsed instanceof Map<?, ?> map) {
                    map.forEach((key, value) -> args.put(String.valueOf(key), value));
                }
            }
        } catch (Exception e) {
            log.debug("工具参数解析失败，使用默认参数：{}", e.getMessage());
        }
        args.put("elderId", targetId);
        Object query = args.get("query");
        if (query == null || String.valueOf(query).isBlank()) {
            args.put("query", question);
        }
        return args;
    }

    private Map<String, Object> message(String role, String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content == null ? "" : content);
        return message;
    }

    private Map<String, Object> toolMessage(String toolCallId, String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "tool");
        message.put("tool_call_id", toolCallId);
        message.put("content", content);
        return message;
    }

    private record AgentRun(String reply, List<Map<String, Object>> steps,
                            List<Map<String, Object>> results, Map<String, Object> pendingAction,
                            List<String> tools) {
    }

    // ------------------------------------------------------------------
    // 意图识别与编排
    // ------------------------------------------------------------------

    private List<String> plan(String question, AgentMemoryStore.Session memory) {
        boolean action = containsAny(question, "转工单", "派单", "转社区", "建工单", "创建工单",
                "转给社区", "安排网格员", "安排社区");
        boolean risk = containsAny(question, "风险", "预测", "评分", "评估");
        boolean adherence = containsAny(question, "依从", "漏服", "没吃", "忘记", "按时",
                "服药情况", "用药情况", "吃了");
        boolean plans = containsAny(question, "计划", "吃什么", "用药时间", "几点吃", "药品", "药盒");
        boolean sos = containsAny(question, "呼救", "sos", "紧急", "报警", "联系不上");
        boolean alerts = containsAny(question, "预警", "异常", "不适", "情绪", "关注", "难受");
        boolean profile = containsAny(question, "年龄", "电话", "档案", "基本信息", "多大");
        boolean knowledge = containsAny(question, "饭前", "饭后", "空腹", "怎么吃", "副作用", "不良反应",
                "注意什么", "注意事项", "禁忌", "一起吃", "相互作用", "跌倒", "便秘", "储存", "过期",
                "能不能吃", "护理", "科普", "怎么办");

        List<String> tools = new ArrayList<>();
        if (!profile && !risk && !adherence && !plans && !sos && !alerts && !action && !knowledge) {
            // 多轮追问（"那她呢""还有呢"）沿用上一轮工具，避免答非所问
            if (memory != null && !memory.getLastTools().isEmpty() && isFollowUp(question)) {
                return memory.getLastTools().stream()
                        .filter(name -> toolRegistry.find(name).map(tool -> !tool.mutating()).orElse(false))
                        .toList();
            }
            // 兜底：综合体检
            return List.of("elder.profile", "plan.list", "record.adherence", "record.alerts",
                    "risk.score", "sos.pending");
        }
        if (profile || action) {
            tools.add("elder.profile");
        }
        if (plans) {
            tools.add("plan.list");
        }
        if (adherence || action) {
            tools.add("record.adherence");
        }
        if (alerts || action) {
            tools.add("record.alerts");
        }
        if (risk || action) {
            tools.add("risk.score");
        }
        if (sos) {
            tools.add("sos.pending");
        }
        if (knowledge) {
            tools.add("knowledge.search");
        }
        if (action) {
            tools.add("workorder.create");
        }
        return tools;
    }

    private boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /** 判断是否为省略主语的追问，如"那她呢""还有呢""继续" */
    private boolean isFollowUp(String question) {
        if (question.length() > 12) {
            return false;
        }
        return containsAny(question, "那", "呢", "继续", "还有", "再", "然后", "怎么样");
    }

    private Map<String, Object> run(AgentTool tool, Map<String, Object> context,
                                    List<Map<String, Object>> steps) {
        long start = System.currentTimeMillis();
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("tool", tool.name());
        step.put("title", tool.title());
        Map<String, Object> result;
        try {
            result = tool.handler().apply(context);
            step.put("status", "success");
        } catch (Exception e) {
            log.warn("智能体工具执行失败，tool={}，原因={}", tool.name(), e.getMessage());
            result = new LinkedHashMap<>();
            result.put("summary", "调用失败：" + e.getMessage());
            result.put("data", Map.of());
            step.put("status", "failed");
        }
        step.put("summary", result.get("summary"));
        step.put("durationMs", System.currentTimeMillis() - start);
        steps.add(step);
        result.put("tool", tool.name());
        return result;
    }

    private Map<String, Object> pendingAction(AgentTool tool, Elder elder) {
        Map<String, Object> action = new LinkedHashMap<>();
        action.put("tool", tool.name());
        action.put("title", tool.title());
        action.put("elderId", elder.getId());
        action.put("elderName", elder.getName());
        action.put("description", "将为「" + elder.getName()
                + "」创建社区照护工单，按风险分自动派给网格员或社区医生，并带 SLA 时限。");
        return action;
    }

    private String compose(List<Map<String, Object>> results, Elder elder,
                           Map<String, Object> pendingAction) {
        if (results.isEmpty() && pendingAction == null) {
            return "暂时没有查到相关数据，可以换个问法，比如「" + elder.getName() + "最近的用药情况」。";
        }
        StringBuilder reply = new StringBuilder();
        for (Map<String, Object> result : results) {
            String summary = String.valueOf(result.get("summary"));
            if (summary != null && !summary.isBlank() && !"null".equals(summary)) {
                reply.append(summary).append("。");
            }
        }
        if (pendingAction != null) {
            reply.append("我可以直接把它转成社区工单，确认后立即派单。");
        } else if (results.isEmpty()) {
            reply.append("暂时没有查到相关数据。");
        }
        return reply.toString();
    }

    // ------------------------------------------------------------------
    // 大模型润色（规则引擎结果的自然语言改写）
    // ------------------------------------------------------------------

    private String polish(String question, List<Map<String, Object>> results,
                          AgentMemoryStore.Session memory) {
        try {
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(message("system", "你是社区居家养老的用药照护助手。只能依据工具返回的真实数据回答，"
                    + "不得编造任何数字或结论；结合最近几轮对话理解代称（她/他/这位老人）；"
                    + "回答控制在 120 字以内，先给结论，再给一条可执行建议。"));
            if (memory != null) {
                for (AgentMemoryStore.Turn turn : memory.getHistory()) {
                    messages.add(message("user", turn.question()));
                    messages.add(message("assistant", turn.answer()));
                }
            }
            messages.add(message("user", "用户问题：" + question + "\n工具返回数据："
                    + objectMapper.writeValueAsString(results)));
            String content = llmClient.chat(messages, List.of(), 0.3).content();
            return content == null || content.isBlank() ? null : content.trim();
        } catch (Exception e) {
            log.warn("大模型润色失败，降级为本地模板，原因={}", e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 工具方法
    // ------------------------------------------------------------------

    private String normalize(String message) {
        if (message == null) {
            return "";
        }
        String trimmed = message.trim();
        return trimmed.length() > MESSAGE_MAX_LENGTH ? trimmed.substring(0, MESSAGE_MAX_LENGTH) : trimmed;
    }

    private String abbreviate(String text) {
        return text.length() > 60 ? text.substring(0, 60) + "…" : text;
    }

    private String toolNames(List<Map<String, Object>> results) {
        List<String> names = results.stream()
                .map(result -> String.valueOf(result.get("tool")))
                .distinct()
                .toList();
        return names.isEmpty() ? "无" : String.join("、", names);
    }
}
