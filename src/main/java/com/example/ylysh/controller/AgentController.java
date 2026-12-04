package com.example.ylysh.controller;

import com.example.ylysh.agent.AgentImageRecognizer;
import com.example.ylysh.agent.AgentPersona;
import com.example.ylysh.agent.AgentRole;
import com.example.ylysh.agent.CareAgentService;
import com.example.ylysh.agent.McpProtocol;
import com.example.ylysh.agent.WakeWordDetector;
import com.example.ylysh.agent.StreamReplayCache;
import com.example.ylysh.agent.stream.AgentStreamProtocol;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.config.TraceIdFilter;
import com.example.ylysh.service.AgentEvaluationService;
import com.example.ylysh.service.AgentFeedbackService;
import com.example.ylysh.service.AgentMetricsService;
import com.example.ylysh.service.AgentPendingActionService;
import com.example.ylysh.service.AgentTrajectoryService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ElderPreferenceService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.ProactiveCareService;
import com.example.ylysh.service.ProactiveDialogService;
import com.example.ylysh.service.ShortTtsService;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 家属端照护决策智能体。
 * <p>
 * 身份与数据范围由 {@code AuthInterceptor} 与业务层双重校验：
 * 只能访问当前家属绑定老人的数据，写操作必须二次确认。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentController {

    private final CareAgentService careAgentService;
    private final ProactiveCareService proactiveCareService;
    private final ProactiveDialogService proactiveDialogService;
    private final LlmClientService llmClientService;
    private final ShortTtsService shortTtsService;
    private final AuditLogService auditLogService;
    private final AgentPendingActionService pendingActionService;
    private final RateLimitService rateLimitService;
    private final StreamReplayCache replayCache;
    private final AgentMetricsService metricsService;
    private final AgentFeedbackService feedbackService;
    private final AgentEvaluationService evaluationService;
    private final AgentTrajectoryService trajectoryService;
    private final ElderPreferenceService preferenceService;
    private final FamilyElderService familyElderService;
    private final AgentImageRecognizer imageRecognizer;
    private final AgentPersona persona;

    /**
     * 流式问答使用独立线程池，避免占用 Tomcat 请求线程；
     * 线程池只承载流式生成，规模固定且有界。
     */
    private final ExecutorService streamExecutor = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "agent-stream");
        thread.setDaemon(true);
        return thread;
    });

    /** SSE 心跳：每 15 秒发一次注释帧，避免代理把长连接判为空闲 */
    private final ScheduledExecutorService heartbeatExecutor =
            Executors.newScheduledThreadPool(1, runnable -> {
                Thread thread = new Thread(runnable, "agent-sse-heartbeat");
                thread.setDaemon(true);
                return thread;
            });

    /**
     * 一次照护问答。
     * body: { message, elderId?, confirmAction?, sessionId?, page?, pageTitle? }
     */
    @PostMapping("/chat")
    public Result<Map<String, Object>> chat(@RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            return Result.fail("请求内容不能为空");
        }
        if (!allow("agent:chat:" + UserContext.getUserId(), 30)) {
            return Result.fail("提问过于频繁，请稍后再试");
        }
        if (!rateLimitService.tryAcquire("agent:daily:" + UserContext.getUserId(), 500, 86_400_000L)) {
            return Result.fail("今日提问次数已达上限，请明天再试");
        }
        String message = body.get("message") == null ? "" : String.valueOf(body.get("message"));
        Long elderId = toLong(body.get("elderId"));
        boolean confirmAction = Boolean.TRUE.equals(body.get("confirmAction"))
                || "true".equalsIgnoreCase(String.valueOf(body.get("confirmAction")));
        String sessionId = normalizeSessionId(body.get("sessionId"));
        String page = body.get("page") == null ? "" : String.valueOf(body.get("page"));
        String pageTitle = body.get("pageTitle") == null ? "" : String.valueOf(body.get("pageTitle"));
        String roleKey = body.get("role") == null ? "" : String.valueOf(body.get("role"));
        Map<String, Object> pageContext = pageContext(body.get("pageContext"));
        try {
            return Result.ok(careAgentService.chat(message, elderId, confirmAction, sessionId,
                    page, pageTitle, roleKey, pageContext));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /**
     * 对话内图片识别：药盒拍照取药名，检查报告拍照取指标。
     * <p>
     * 只做图片转文字/指标整理，不落病例、不下诊断；云端 OCR 不可用时返回降级提示，
     * 由家属直接补一句文字继续问。
     */
    @PostMapping("/image")
    public Result<Map<String, Object>> image(@RequestParam("file") MultipartFile file,
                                             @RequestParam(value = "kind", defaultValue = "box") String kind,
                                             @RequestParam(value = "elderId", required = false) Long elderId) {
        if (!allow("agent:image:" + UserContext.getUserId(), 20)) {
            return Result.fail("图片识别过于频繁，请稍后再试");
        }
        if (file == null || file.isEmpty()) {
            return Result.fail("图片不能为空");
        }
        if (file.getSize() > 10 * 1024 * 1024) {
            return Result.fail("图片不能超过 10MB，请压缩后再试");
        }
        String contentType = file.getContentType();
        if (contentType == null || !contentType.toLowerCase().startsWith("image/")) {
            return Result.fail("请上传图片文件（jpg/png/webp 等）");
        }
        if (elderId != null && !canReadElder(elderId)) {
            return Result.fail("无权为未绑定的老人识别图片");
        }
        try {
            Map<String, Object> data = imageRecognizer.recognize(file.getBytes(), kind);
            auditLogService.record("agent.image.recognize", "elder", elderId,
                    "对话内图片识别：" + kind + "；" + data.get("message"), elderId);
            return Result.ok(data);
        } catch (IOException e) {
            log.warn("读取上传图片失败：{}", e.getMessage());
            return Result.fail("读取图片失败，请重试");
        }
    }

    /**
     * 角色清单：前端据此渲染模式切换条。
     * <p>
     * 每个角色带自己的名称、说明与快捷问题；工具白名单不下发——
     * 那是模型侧约束，前端知道了也做不了什么，反而会诱使前端自己拼工具调用。
     */
    @GetMapping("/roles")
    public Result<Map<String, Object>> roles() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", AgentRole.catalog());
        data.put("defaultRole", AgentRole.SAFETY);
        data.put("note", "角色只收窄模型可见工具与口吻约束，明确意图的取数不会被角色拦掉");
        return Result.ok(data);
    }

    /**
     * 数字人形象配置：名称、形象、音色与唤醒词。
     * <p>
     * 前端启动时读一次，用于欢迎语、面板标题与语音唤醒词，避免前端写死一份、
     * 后端配置另一份。配置项见 {@code care.agent.persona.*}。
     */
    @GetMapping("/persona")
    public Result<Map<String, Object>> persona() {
        return Result.ok(persona.describe());
    }

    /**
     * 唤醒词检测（文本层）。
     * <p>
     * 给设备端用：ASR 之后先问一次"这句有没有在叫助手"，命中再走 /chat。
     * 明确不是声学唤醒——真正的本地唤醒词检测需要 KWS 模型与常驻麦克风，
     * 当前阶段用文本层等价能力解决"闲聊被当成指令"的问题，成本低得多。
     */
    @PostMapping("/wake")
    public Result<Map<String, Object>> wake(@RequestBody(required = false) Map<String, Object> body) {
        String text = body == null || body.get("text") == null ? "" : String.valueOf(body.get("text"));
        WakeWordDetector.Result result = WakeWordDetector.detect(text,
                WakeWordDetector.DEFAULT_MIN_COMMAND, persona.wakeWords());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("woke", result.woke());
        data.put("command", result.command());
        data.put("matched", result.matched());
        data.put("confidence", result.confidence());
        data.put("note", result.note());
        data.put("wakeWords", persona.wakeWords());
        data.put("mode", "text-after-asr");
        data.put("limitation", "文本层唤醒：作用在语音识别结果上，不做声学唤醒词检测；"
                + "未配置麦克风常驻的设备请由端侧先做 VAD/按键触发");
        return Result.ok(data);
    }

    /**
     * 流式问答（SSE）：事件 meta/delta/reset/done/error，前端逐段渲染。
     * body 与 /chat 一致，额外支持 resume=true 用于断线后回放 60 秒内的完整结果。
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamChat(@RequestBody(required = false) Map<String, Object> body) {
        SseEmitter emitter = new SseEmitter(60_000L);
        if (body == null) {
            sendEvent(emitter, AgentStreamProtocol.EVENT_ERROR, Map.of("message", "请求内容不能为空"));
            emitter.complete();
            return emitter;
        }
        Long userId = UserContext.getUserId();
        if (!allow("agent:stream:" + userId, 30)) {
            sendEvent(emitter, AgentStreamProtocol.EVENT_ERROR, Map.of("message", "提问过于频繁，请稍后再试"));
            emitter.complete();
            return emitter;
        }
        if (!rateLimitService.tryAcquire("agent:daily:" + userId, 500, 86_400_000L)) {
            sendEvent(emitter, AgentStreamProtocol.EVENT_ERROR, Map.of("message", "今日提问次数已达上限，请明天再试"));
            emitter.complete();
            return emitter;
        }
        String message = body.get("message") == null ? "" : String.valueOf(body.get("message"));
        Long elderId = toLong(body.get("elderId"));
        boolean confirmAction = Boolean.TRUE.equals(body.get("confirmAction"))
                || "true".equalsIgnoreCase(String.valueOf(body.get("confirmAction")));
        String sessionId = normalizeSessionId(body.get("sessionId"));
        String page = body.get("page") == null ? "" : String.valueOf(body.get("page"));
        String pageTitle = body.get("pageTitle") == null ? "" : String.valueOf(body.get("pageTitle"));
        // 注意：这里的 role 是「用户身份」（家属/社区），与智能体角色（用药安全/依从复盘…）不是一回事，
        // 所以智能体角色单独叫 roleKey，避免两套概念在日志里混成一个
        String roleKey = body.get("role") == null ? "" : String.valueOf(body.get("role"));
        String role = UserContext.getRole();
        // 对象级上下文：用户正打开某条计划/病例/记录时，把对象 id 带进来，
        // 「把这条改到 8 点」才能落到具体那条，而不是按药名猜或要求用户报 id
        Map<String, Object> pageContext = pageContext(body.get("pageContext"));

        // 断线恢复：同一用户同一会话 60 秒内已生成过完整结果时直接回放
        if (Boolean.TRUE.equals(body.get("resume"))) {
            StreamReplayCache.Entry cached = replayCache.get(userId + ":" + sessionId);
            if (cached != null) {
                metricsService.streamStarted();
                streamExecutor.submit(() -> {
                    UserContext.setUserId(userId);
                    UserContext.setRole(role);
                    try {
                        sendEvent(emitter, AgentStreamProtocol.EVENT_META, Map.of("sessionId", sessionId, "resumed", true));
                        sendEvent(emitter, AgentStreamProtocol.EVENT_RESET, Map.of());
                        sendEvent(emitter, AgentStreamProtocol.EVENT_DELTA, Map.of("text", cached.text()));
                        sendEvent(emitter, AgentStreamProtocol.EVENT_DONE, cached.data());
                    } finally {
                        metricsService.streamFinished(true);
                        emitter.complete();
                        UserContext.clear();
                    }
                });
                return emitter;
            }
        }

        // 在异步线程中生成，控制器先返回 emitter，前端才能边生成边收到增量
        metricsService.streamStarted();
        ScheduledFuture<?> heartbeat = startHeartbeat(emitter);
        streamExecutor.submit(() -> {
            UserContext.setUserId(userId);
            UserContext.setRole(role);
            boolean success = false;
            try {
                careAgentService.streamChat(message, elderId, confirmAction, sessionId, page, pageTitle,
                        roleKey, pageContext, (event, data) -> sendEvent(emitter, event, data));
                success = true;
                emitter.complete();
            } catch (Exception e) {
                log.warn("流式问答异常结束：{}", e.getMessage());
                emitter.completeWithError(e);
            } finally {
                heartbeat.cancel(false);
                metricsService.streamFinished(success);
                UserContext.clear();
            }
        });
        return emitter;
    }

    /** 浏览器端 TTS：短文本合成 + 进程内缓存，失败时返回 fallback 由前端降级 */
    @PostMapping("/tts")
    public Result<Map<String, Object>> tts(@RequestBody(required = false) Map<String, Object> body) {
        if (!allow("agent:tts:" + UserContext.getUserId(), 20)) {
            return Result.fail("语音请求过于频繁，请稍后再试");
        }
        String text = body == null || body.get("text") == null ? "" : String.valueOf(body.get("text"));
        try {
            return Result.ok(shortTtsService.synthesize(text));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /**
     * 回答反馈：除审计与计数器外，连同工具轨迹一起落 agent_feedback，
     * 成为可回流到 golden set 与提示词迭代的评测样本。
     */
    @PostMapping("/feedback")
    public Result<Map<String, Object>> feedback(@RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            return Result.fail("请求内容不能为空");
        }
        String rating = body.get("rating") == null ? "" : String.valueOf(body.get("rating"));
        if (!"up".equals(rating) && !"down".equals(rating)) {
            return Result.fail("反馈类型不合法");
        }
        Long elderId = toLong(body.get("elderId"));
        String question = text(body.get("question"));
        String answer = text(body.get("answer"));
        String sessionId = text(body.get("sessionId"));
        String provider = text(body.get("provider"));
        String traceId = body.get("traceId") == null
                ? MDC.get(TraceIdFilter.TRACE_ID) : text(body.get("traceId"));

        metricsService.feedback(rating);
        auditLogService.record("agent.feedback", "elder", elderId,
                "AI 回答反馈：" + rating + "；问题：" + abbreviate(question)
                        + "；回答：" + abbreviate(answer) + "；traceId：" + traceId, elderId);
        boolean persisted = feedbackService.record(UserContext.getUserId(), elderId, sessionId,
                question, answer, rating, provider, body.get("steps"), traceId);
        return Result.ok(Map.of("recorded", true, "rating", rating, "persisted", persisted));
    }

    /**
     * 智能体评测报告：工具选择回归、写操作安全、反馈统计、答案有据率与差评样本。
     * 不返回老人隐私明细；管理后台与社区端令牌由 AuthInterceptor 拦截。
     */
    @GetMapping("/evaluation")
    public Result<Map<String, Object>> evaluation(
            @RequestParam(required = false, defaultValue = "30") int days) {
        // 差评样本带原始问句与回答，只有管理员视角才给全量；家属端只汇总自己提交的那些
        Long badCaseOwner = UserContext.ROLE_ADMIN.equals(UserContext.getRole())
                ? null : UserContext.getUserId();
        return Result.ok(evaluationService.evaluate(days, badCaseOwner));
    }

    /**
     * 智能体轨迹复盘：该查的工具查了没有、答复有没有通过事实校验、是否越界断言。
     * 管理员看全量，其他人只看自己账号的轨迹——问句里有老人隐私。
     */
    @GetMapping("/trajectory/report")
    public Result<Map<String, Object>> trajectoryReport(
            @RequestParam(required = false, defaultValue = "7") int days) {
        Long owner = UserContext.ROLE_ADMIN.equals(UserContext.getRole())
                ? null : UserContext.getUserId();
        return Result.ok(trajectoryService.report(days, owner));
    }

    /** 轨迹明细：供人工抽检与差评复盘时对照 */
    @GetMapping("/trajectory/recent")
    public Result<List<Map<String, Object>>> trajectoryRecent(
            @RequestParam(required = false, defaultValue = "20") int limit) {
        Long owner = UserContext.ROLE_ADMIN.equals(UserContext.getRole())
                ? null : UserContext.getUserId();
        return Result.ok(trajectoryService.recent(limit, owner));
    }

    /**
     * 长期沟通偏好：称呼与忌讳话题，跨会话生效。
     * 只存"怎么说话"，不存任何医学事实——那类信息必须来自病历与用药计划。
     */
    @GetMapping("/preferences")
    public Result<Map<String, Object>> preferences(@RequestParam Long elderId) {
        if (!canReadElder(elderId)) {
            return Result.fail("无权查看该老人的偏好设置");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("items", preferenceService.load(elderId));
        return Result.ok(data);
    }

    /** 撤销一条偏好：用户说了「以后别这么叫我」之后，要能自己收回去 */
    @DeleteMapping("/preferences/{key}")
    public Result<Map<String, Object>> forgetPreference(@PathVariable String key,
                                                        @RequestParam Long elderId) {
        if (!canWriteElder(elderId)) {
            return Result.fail("无权修改该老人的偏好设置");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("removed", preferenceService.forget(elderId, key));
        data.put("key", key);
        return Result.ok(data);
    }

    /** 管理员看全量，家属只看自己绑定范围内的老人 */
    private boolean canReadElder(Long elderId) {
        if (elderId == null) {
            return false;
        }
        if (UserContext.ROLE_ADMIN.equals(UserContext.getRole())) {
            return true;
        }
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        return elderIds != null && elderIds.contains(elderId);
    }

    /** 只读成员可以看偏好，但不能改 */
    private boolean canWriteElder(Long elderId) {
        if (elderId == null) {
            return false;
        }
        return UserContext.ROLE_ADMIN.equals(UserContext.getRole())
                || familyElderService.canWrite(UserContext.getUserId(), elderId);
    }

    /** 差评样本：点踩后可立即复核，确认后补入标注集形成回归用例 */
    @GetMapping("/feedback/bad-cases")
    public Result<List<Map<String, Object>>> badCases(
            @RequestParam(required = false, defaultValue = "10") int limit) {
        Long owner = UserContext.ROLE_ADMIN.equals(UserContext.getRole())
                ? null : UserContext.getUserId();
        return Result.ok(feedbackService.badCases(limit, owner));
    }

    /** 待确认操作列表：刷新页面后仍可继续处理 */
    @GetMapping("/pending")
    public Result<List<Map<String, Object>>> pending() {
        return Result.ok(pendingActionService.listPending(UserContext.getUserId()).stream()
                .map(pendingActionService::toVo)
                .toList());
    }

    /** 确认并执行待办写操作，幂等；高风险操作需 secondConfirm=true 再确认一次 */
    @PostMapping("/pending/{id}/confirm")
    public Result<Map<String, Object>> confirmPending(@PathVariable Long id,
                                                      @RequestBody(required = false) Map<String, Object> body) {
        boolean secondConfirm = body != null && Boolean.TRUE.equals(body.get("secondConfirm"))
                || body != null && "true".equalsIgnoreCase(String.valueOf(body.get("secondConfirm")));
        try {
            return Result.ok(careAgentService.confirmPending(id, secondConfirm));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 忽略待办写操作 */
    @PostMapping("/pending/{id}/dismiss")
    public Result<Map<String, Object>> dismissPending(@PathVariable Long id) {
        try {
            return Result.ok(careAgentService.dismissPending(id));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    private boolean allow(String key, int limitPerMinute) {
        return rateLimitService.tryAcquire(key, limitPerMinute, 60_000L);
    }

    private ScheduledFuture<?> startHeartbeat(SseEmitter emitter) {
        ScheduledFuture<?> future = heartbeatExecutor.scheduleAtFixedRate(() -> {
            try {
                emitter.send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException e) {
                log.debug("SSE 心跳结束：{}", e.getMessage());
            }
        }, 15, 15, TimeUnit.SECONDS);
        emitter.onCompletion(() -> future.cancel(false));
        emitter.onTimeout(() -> future.cancel(false));
        emitter.onError(error -> future.cancel(false));
        return future;
    }

    private void sendEvent(SseEmitter emitter, String event, Object data) {
        // 协议门禁：未在 AgentStreamProtocol 登记的事件直接丢弃，避免后端拼写漂移污染前端
        if (!AgentStreamProtocol.isEvent(event)) {
            log.warn("忽略未登记的流式事件：{}", event);
            return;
        }
        Object payload = AgentStreamProtocol.decorate(event, data);
        try {
            emitter.send(SseEmitter.event().name(event).data(payload, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            // 客户端断开时停止推送，避免异常日志刷屏
            log.debug("SSE 连接已关闭：{}", e.getMessage());
        }
    }

    @PreDestroy
    public void shutdownExecutor() {
        streamExecutor.shutdownNow();
        heartbeatExecutor.shutdownNow();
    }

    private String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String abbreviate(Object value) {
        String text = value == null ? "" : String.valueOf(value).trim();
        return text.length() > 80 ? text.substring(0, 80) + "…" : text;
    }

    /** 智能体当前可用工具，供前端展示能力边界 */
    @GetMapping("/tools")
    public Result<List<Map<String, Object>>> tools() {
        return Result.ok(careAgentService.tools());
    }

    /**
     * 按 MCP tools/list 契约导出工具清单，便于把现有 Skills 迁移到
     * ModelEngine Nexent / AgentArts 等智能体平台。
     * <p>
     * 真正的调用走 {@code POST /api/agent/mcp} 的 {@code tools/call}；
     * 这里是同一份工具定义的只读视图，两处共用一个构造器，字段不会漂移。
     */
    @GetMapping("/mcp/tools")
    public Result<Map<String, Object>> mcpTools() {
        List<Map<String, Object>> exported = McpProtocol.toolList(careAgentService.tools());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tools", exported);
        data.put("count", exported.size());
        data.put("protocol", McpProtocol.LATEST_PROTOCOL);
        data.put("supportedProtocols", McpProtocol.SUPPORTED_PROTOCOLS);
        data.put("serverInfo", Map.of("name", McpProtocol.SERVER_NAME,
                "title", McpProtocol.TITLE, "version", McpProtocol.VERSION));
        data.put("endpoint", "POST /api/agent/mcp");
        return Result.ok(data);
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

    /** 家属端巡检预警列表，可按当前关注的老人过滤 */
    @GetMapping("/alerts")
    public Result<List<Map<String, Object>>> alerts(
            @RequestParam(required = false) Long elderId) {
        try {
            return Result.ok(proactiveCareService.listForFamily(elderId));
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 立即巡检：只扫描当前家属绑定的老人，可按 elderId 限定范围 */
    @PostMapping("/alerts/scan")
    public Result<Map<String, Object>> scan(
            @RequestBody(required = false) Map<String, Object> body) {
        Long elderId = body == null ? null : toLong(body.get("elderId"));
        try {
            return Result.ok(proactiveCareService.scanForFamily(elderId));
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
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

    /**
     * 主动对话：巡检命中风险后系统先开口的那几句，家属打开助手页即看到。
     * 返回未读列表与未读数，前端据此决定是否插入一条「对方先说」的气泡。
     */
    @GetMapping("/proactive")
    public Result<Map<String, Object>> proactive() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("unread", proactiveDialogService.unread());
        data.put("count", proactiveDialogService.unreadCount());
        return Result.ok(data);
    }

    /** 主动对话历史（含已读/已回复），用于回看系统什么时候找过你 */
    @GetMapping("/proactive/recent")
    public Result<List<Map<String, Object>>> proactiveRecent(
            @RequestParam(defaultValue = "10") int limit) {
        return Result.ok(proactiveDialogService.recent(limit));
    }

    /** 已读：家属看到开场白后调用，避免同一句话反复弹 */
    @PostMapping("/proactive/{id}/read")
    public Result<Map<String, Object>> markProactiveRead(@PathVariable Long id) {
        try {
            return Result.ok(proactiveDialogService.markRead(id));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 已回复：家属点了快捷回复或自己打字后调用，随后照常走 /chat 拿答案 */
    @PostMapping("/proactive/{id}/reply")
    public Result<Map<String, Object>> markProactiveReplied(@PathVariable Long id) {
        try {
            return Result.ok(proactiveDialogService.markReplied(id));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 忽略：不想被这句话打扰 */
    @PostMapping("/proactive/{id}/dismiss")
    public Result<Map<String, Object>> dismissProactive(@PathVariable Long id) {
        try {
            return Result.ok(proactiveDialogService.dismiss(id));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /**
     * 清洗对象级上下文：只接受白名单字段，值限定为数字或短字符串。
     * <p>
     * 前端把 route.query 里「当前打开的对象 id」放进 pageContext，
     * 但 query 也可能被用户手工改写，因此不能原样塞进工具参数——
     * 只放行会用于定位对象的几个键，且长度受限，避免被当成提示词注入。
     */
    private Map<String, Object> pageContext(Object raw) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (raw == null) {
            return data;
        }
        Map<?, ?> source;
        if (raw instanceof Map<?, ?> map) {
            source = map;
        } else {
            try {
                Object parsed = new com.fasterxml.jackson.databind.ObjectMapper()
                        .readValue(String.valueOf(raw), Object.class);
                source = parsed instanceof Map<?, ?> map ? map : Map.of();
            } catch (Exception e) {
                return data;
            }
        }
        java.util.Set<String> allowed = java.util.Set.of(
                "elderId", "planId", "caseId", "taskId", "reminderId",
                "followupId", "alertId", "noteId", "recordId", "vitalId");
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (data.size() >= allowed.size()) {
                break;
            }
            String key = String.valueOf(entry.getKey());
            if (!allowed.contains(key)) {
                continue;
            }
            Object value = entry.getValue();
            String text = value == null ? "" : String.valueOf(value).trim();
            if (text.isEmpty() || text.length() > 32) {
                continue;
            }
            if (text.matches("\\d{1,18}")) {
                data.put(key, Long.valueOf(text));
            } else {
                data.put(key, text);
            }
        }
        return data;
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
