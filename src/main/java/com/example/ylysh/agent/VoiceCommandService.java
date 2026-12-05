package com.example.ylysh.agent;

import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.HuaweiCloudService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 语音指令编排：把「一段语音/一句话」变成「智能体的一次完整执行」。
 * <p>
 * 链路固定为五步，任何一步都不跳过：
 * <ol>
 *   <li><b>识别</b>：有云端 ASR 就用，没有就由前端浏览器识别后把文本传进来；</li>
 *   <li><b>整理</b>：剥唤醒词、口水话，中文数字转阿拉伯数字；</li>
 *   <li><b>理解</b>：控制指令（确认/取消/重复/帮助）与页面导航直接处理，
 *       其余交给 {@link CareAgentService} 的意图规划与工具执行；</li>
 *   <li><b>执行</b>：复用智能体既有的取数、写操作二次确认、事实校验与安全边界；</li>
 *   <li><b>反馈</b>：返回适合朗读的短句、是否待确认、命中的能力与下一步建议。</li>
 * </ol>
 * 这样语音入口和文字入口共用同一套业务能力，不会出现「语音能查、页面不能改」
 * 或两份意图规则互相漂移的问题。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VoiceCommandService {

    /** 和文字问答一致的上限，避免超长语音把模型上下文撑爆 */
    private static final int MAX_TEXT_LENGTH = 500;
    /** 朗读短句上限：老人听两句话能抓住重点，再长就要看屏幕 */
    private static final int SPOKEN_MAX_LENGTH = 170;

    private final CareAgentService careAgentService;
    private final HuaweiCloudService huaweiCloudService;
    private final AgentToolRegistry toolRegistry;
    private final AgentPersona persona;
    private final AuditLogService auditLogService;

    /**
     * 处理一次文本形态的语音指令。
     * body 与 /api/agent/chat 对齐，额外接受 asrText / source 便于审计。
     */
    public Map<String, Object> handle(Map<String, Object> body) {
        Map<String, Object> source = body == null ? Map.of() : body;
        String raw = text(source.get("text"));
        if (raw.isBlank()) {
            return prompt("EMPTY", "我在，请说要做什么。比如「她今天吃药了吗」或「打开预警页面」。");
        }
        if (raw.length() > MAX_TEXT_LENGTH) {
            raw = raw.substring(0, MAX_TEXT_LENGTH);
        }
        String normalized = VoiceCommandParser.normalize(raw, persona.wakeWords());
        if (normalized.isBlank()) {
            return prompt("WAKE", "我在，您接着说就行。");
        }

        VoiceCommandParser.Kind kind = VoiceCommandParser.classify(normalized);
        if (kind == VoiceCommandParser.Kind.HELP) {
            return help();
        }
        if (kind == VoiceCommandParser.Kind.REPEAT) {
            Map<String, Object> data = base("REPEAT", "好的，我再说一遍。");
            data.put("repeat", true);
            data.put("spoken", "好的，我再说一遍。");
            return data;
        }
        if (kind == VoiceCommandParser.Kind.EXIT) {
            Map<String, Object> data = base("EXIT", "好的，语音对话先到这里。需要时再叫我。");
            data.put("exitVoice", true);
            return data;
        }
        // 「返回上一页」是导航动作，不是业务问答
        if (kind == VoiceCommandParser.Kind.COMMAND && VoiceCommandCatalog.isBack(normalized)) {
            return navigate("__back__", "上一页", "好的，返回上一页。");
        }
        VoiceCommandCatalog.Module module = kind == VoiceCommandParser.Kind.COMMAND
                ? VoiceCommandCatalog.matchModule(normalized) : null;
        if (module != null) {
            return navigate(module.path(), module.title(), "已为你打开「" + module.title() + "」。");
        }

        return delegate(raw, normalized, source, kind);
    }

    /** 把文本交给智能体执行，并把结果包装成语音友好的结构 */
    private Map<String, Object> delegate(String raw, String normalized, Map<String, Object> source,
                                         VoiceCommandParser.Kind kind) {
        Long elderId = toLong(source.get("elderId"));
        boolean confirm = toBoolean(source.get("confirm"));
        String sessionId = text(source.get("sessionId"));
        String page = text(source.get("page"));
        String pageTitle = text(source.get("pageTitle"));
        String role = text(source.get("role"));
        Map<String, Object> pageContext = castMap(source.get("pageContext"));
        try {
            Map<String, Object> chat = careAgentService.chat(normalized, elderId, confirm, sessionId,
                    page, pageTitle, role, pageContext);
            Map<String, Object> data = new LinkedHashMap<>(chat);
            Object pending = chat.get("pendingAction");
            boolean needsConfirm = pending instanceof Map<?, ?> map && !map.isEmpty();
            String reply = text(chat.get("reply"));
            String spoken = VoiceCommandParser.spoken(reply, SPOKEN_MAX_LENGTH);
            if (needsConfirm && !spoken.contains("确认")) {
                spoken = clamp(spoken + " 需要你确认，请说确认或者取消。", SPOKEN_MAX_LENGTH + 30);
            }
            // 优先用「实际执行的工具 / 待确认工具」标注意图，其次才看短语匹配。
            // 这样「添加阿司匹林」这类短语表没覆盖全的说法，也不会被标成别的能力。
            String executedTool = executedTool(chat, pending);
            VoiceCommandCatalog.Command command = commandForTool(executedTool);
            if (command == null) {
                command = VoiceCommandCatalog.matchCommand(normalized, mergedCommands());
            }
            Map<String, Object> intent = new LinkedHashMap<>();
            intent.put("kind", kind == VoiceCommandParser.Kind.CONFIRM ? "confirm"
                    : kind == VoiceCommandParser.Kind.CANCEL ? "cancel" : "chat");
            if (command != null) {
                intent.put("tool", command.tool());
                intent.put("title", command.title());
                intent.put("group", command.group());
            }
            intent.put("needsConfirm", needsConfirm);
            data.put("kind", "chat");
            data.put("spoken", spoken);
            data.put("voice", voiceBlock(raw, normalized, intent, spoken));
            // 前端按 pendingAction 渲染确认卡片，这里只补充一句语音提示
            if (needsConfirm && !reply.contains("确认")) {
                data.put("reply", reply + " 确认后我再执行，请说「确认」或「取消」。");
            }
            try {
                auditLogService.record("agent.voice.command", "elder", elderId,
                        "语音指令：" + abbreviate(normalized) + "；命中意图："
                                + (command == null ? "智能体自动规划" : command.title()), elderId);
            } catch (RuntimeException e) {
                // 审计写失败不能把已经执行的业务结果吞掉
                log.warn("语音指令审计记录失败：{}", e.getMessage());
            }
            return data;
        } catch (RuntimeException e) {
            log.warn("语音指令执行失败：{}", e.getMessage());
            return fail("FAILED", e.getMessage() == null ? "这次没有执行成功，请再说一次。" : e.getMessage());
        }
    }

    private Map<String, Object> help() {
        Map<String, Object> catalog = VoiceCommandCatalog.help(toolRegistry.describe());
        List<String> examples = new ArrayList<>();
        for (VoiceCommandCatalog.Module module : VoiceCommandCatalog.modules()) {
            if (!module.examples().isEmpty()) {
                examples.add(module.examples().get(0));
            }
            if (examples.size() >= 4) {
                break;
            }
        }
        examples.add("她今天吃药了吗");
        examples.add("把阿司匹林改到晚上八点");
        String reply = "我可以查用药、依从率、异常预警、风险、位置与设备，也能直接打开各个页面。"
                + "比如您可以说：打开预警页面、她今天吃药了吗、提醒她吃药、把阿司匹林改到晚上八点。";
        Map<String, Object> data = base("HELP", reply);
        data.put("spoken", "我可以查用药记录、预警和风险，也能帮你打开页面。比如你可以说，打开预警页面。");
        data.put("voiceCatalog", catalog);
        data.put("suggestions", examples.stream().distinct().limit(6).toList());
        data.put("voice", voiceBlock("", "帮助", Map.of("kind", "help"), text(data.get("spoken"))));
        return data;
    }

    private Map<String, Object> navigate(String path, String title, String reply) {
        Map<String, Object> data = base("NAVIGATE", reply);
        Map<String, Object> navigation = new LinkedHashMap<>();
        navigation.put("path", path);
        navigation.put("title", title);
        data.put("navigation", navigation);
        data.put("spoken", reply);
        data.put("voice", voiceBlock("", "", Map.of("kind", "navigate", "title", title), reply));
        return data;
    }

    /** 音频入口：云端 ASR 可用就转写后走同一条处理链；不可用返回可降级提示，而不是硬报错 */
    public Map<String, Object> handleAudio(MultipartFile file, Map<String, Object> params) {
        if (file == null || file.isEmpty()) {
            return fail("EMPTY_AUDIO", "没有收到音频，请按住说话后重试。");
        }
        if (!huaweiCloudService.isConfigured()) {
            Map<String, Object> data = fail("ASR_UNAVAILABLE",
                    "云端语音识别未配置。请在 Chrome 或 Edge 中使用浏览器语音输入，识别后会自动发送。");
            data.put("degraded", true);
            data.put("browserFallback", true);
            return data;
        }
        Path saved = null;
        try {
            saved = saveTemp(file);
            String text = huaweiCloudService.speechToText(saved.toFile());
            if (text == null || text.isBlank()) {
                Map<String, Object> data = prompt("ASR_EMPTY", "没有听清，请再说一次。");
                data.put("degraded", false);
                return data;
            }
            Map<String, Object> body = new LinkedHashMap<>(params == null ? Map.of() : params);
            body.put("text", text);
            Map<String, Object> data = handle(body);
            data.put("asrText", text);
            data.put("asrSource", "huawei-sis");
            return data;
        } catch (Exception e) {
            log.warn("语音识别失败：{}", e.getMessage());
            Map<String, Object> data = fail("ASR_FAILED", "语音识别失败，请再说一次，或改用文字输入。");
            data.put("degraded", true);
            data.put("browserFallback", true);
            return data;
        } finally {
            if (saved != null) {
                try {
                    Files.deleteIfExists(saved);
                } catch (Exception ignored) {
                    // 临时文件删除失败不影响本次识别
                }
            }
        }
    }

    /** 语音能力状态：前端据此决定提示「云端识别」还是「浏览器识别」 */
    public Map<String, Object> status() {
        boolean cloud = huaweiCloudService.isConfigured();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("cloudAsr", cloud);
        data.put("cloudTts", cloud);
        data.put("browserAsr", true);
        data.put("mode", cloud ? "cloud" : "browser");
        data.put("degraded", !cloud);
        data.put("wakeWords", persona.wakeWords());
        data.put("personaName", persona.name());
        data.put("voice", persona.voice());
        data.put("moduleCount", VoiceCommandCatalog.modules().size());
        data.put("commandCount", mergedCommands().size());
        // 语音识别与文本检索共用同一份知识关键词全集，便于前端展示覆盖规模
        data.put("knowledgeKeywords", AgentIntentPlanner.knowledgeHints().size());
        data.put("endpoints", Map.of(
                "command", "POST /api/agent/voice/command",
                "audio", "POST /api/agent/voice/audio",
                "catalog", "GET /api/agent/voice/catalog"));
        data.put("note", cloud
                ? "华为云 SIS 已配置：设备端可直接上传音频，服务端完成识别。"
                : "未配置华为云 AK/SK：使用浏览器语音识别，文本经同一套意图与工具链执行；"
                + "设备端可配置后改用云端识别。");
        return data;
    }

    /** 全量语音目录：页面导航 + 各业务域示例句 + 所有已注册工具的通用说法 */
    public Map<String, Object> catalog() {
        Map<String, Object> data = new LinkedHashMap<>(VoiceCommandCatalog.help(toolRegistry.describe()));
        data.put("status", status());
        return data;
    }

    private Map<String, Object> prompt(String kind, String message) {
        Map<String, Object> data = base(kind, message);
        data.put("spoken", message);
        data.put("voice", voiceBlock("", "", Map.of("kind", kind.toLowerCase(Locale.ROOT)), message));
        return data;
    }

    private Map<String, Object> fail(String kind, String message) {
        Map<String, Object> data = base(kind, message);
        data.put("spoken", message);
        data.put("failed", true);
        data.put("voice", voiceBlock("", "", Map.of("kind", "failed"), message));
        return data;
    }

    private Map<String, Object> base(String kind, String reply) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kind", kind);
        data.put("reply", reply);
        data.put("steps", List.of());
        data.put("pendingAction", null);
        data.put("suggestions", List.of());
        data.put("provider", "语音指令");
        data.put("agentVersion", AgentPrompt.versionLabel());
        data.put("latencyMs", 0);
        return data;
    }

    private Map<String, Object> voiceBlock(String recognized, String normalized,
                                           Map<String, Object> intent, String spoken) {
        Map<String, Object> voice = new LinkedHashMap<>();
        voice.put("recognized", recognized == null ? "" : recognized);
        voice.put("normalized", normalized == null ? "" : normalized);
        voice.put("intent", intent);
        voice.put("spoken", spoken == null ? "" : spoken);
        voice.put("wakeWords", persona.wakeWords());
        return voice;
    }

    private List<VoiceCommandCatalog.Command> mergedCommands() {
        return VoiceCommandCatalog.mergedCommands(toolRegistry.describe());
    }

    /** 从待确认动作或执行轨迹里取本轮真正落到的工具 */
    private String executedTool(Map<String, Object> chat, Object pending) {
        if (pending instanceof Map<?, ?> map) {
            String tool = text(map.get("tool"));
            if (!tool.isBlank()) {
                return tool;
            }
        }
        Object steps = chat.get("steps");
        if (steps instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> step) {
                    String tool = text(step.get("tool"));
                    if (!tool.isBlank()) {
                        return tool;
                    }
                }
            }
        }
        return "";
    }

    private VoiceCommandCatalog.Command commandForTool(String tool) {
        if (tool == null || tool.isBlank()) {
            return null;
        }
        for (VoiceCommandCatalog.Command command : mergedCommands()) {
            if (tool.equals(command.tool())) {
                return command;
            }
        }
        return null;
    }

    private Path saveTemp(MultipartFile file) throws Exception {
        String original = file.getOriginalFilename();
        String suffix = ".wav";
        if (original != null && original.lastIndexOf('.') >= 0) {
            String ext = original.substring(original.lastIndexOf('.')).toLowerCase(Locale.ROOT);
            if (ext.matches("\\.[a-z0-9]{1,5}")) {
                suffix = ext;
            }
        }
        Path temp = Files.createTempFile("voice-command-", suffix);
        file.transferTo(temp.toFile());
        return temp;
    }

    /** 只取声明内的对象上下文，避免把任意 query 字段带进工具参数 */
    private Map<String, Object> castMap(Object raw) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (!(raw instanceof Map<?, ?> map)) {
            return data;
        }
        List<String> allowed = List.of("elderId", "planId", "caseId", "taskId", "reminderId",
                "followupId", "alertId", "noteId", "recordId", "vitalId");
        map.forEach((key, value) -> {
            String name = String.valueOf(key);
            if (allowed.contains(name) && value != null) {
                data.put(name, value);
            }
        });
        return data;
    }

    private static String clamp(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 80 ? text : text.substring(0, 80) + "…";
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String string && !string.isBlank()) {
            try {
                return Long.valueOf(string.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static boolean toBoolean(Object value) {
        return Boolean.TRUE.equals(value) || "true".equalsIgnoreCase(String.valueOf(value));
    }
}