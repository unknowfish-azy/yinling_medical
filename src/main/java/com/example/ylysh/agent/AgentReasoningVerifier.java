package com.example.ylysh.agent;

import com.example.ylysh.service.LlmClientService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 答复自校验层：生成 → 校验 → 修订。
 * <p>
 * 取自 DeepSeekMath-V2 的 self-verifiable reasoning 思路：最终答复不再由生成器一次定稿，
 * 而是再让一个只做检查的复核器判断「是否答到点上、数字是否挂对指标、是否越界」，
 * 有问题时给出修订稿。复核器不接触新的业务数据，修订稿还必须重新通过
 * {@link GroundingGuard} 的数字校验，才允许替换原答复——避免「越改越离谱」。
 * <p>
 * 复核失败、超时或返回格式不对时静默保留原答复，不影响主链路可用性。
 */
@Slf4j
@Component
public class AgentReasoningVerifier {

    /** 复核器单次输入的证据上限，避免把整份工具结果塞进提示词 */
    private static final int EVIDENCE_MAX_CHARS = 4000;

    /** 修订稿长度上限：主提示要求 120 字，这里留出余量，超长视为不可采纳 */
    private static final int REVISED_MAX_CHARS = 200;

    private static final ObjectMapper PARSER = new ObjectMapper();

    /** 模型调用抽象：生产环境走 LlmClientService，单元测试直接注入桩 */
    @FunctionalInterface
    interface ModelCaller {
        String complete(List<Map<String, Object>> messages) throws Exception;
    }

    private final ModelCaller caller;
    private final ObjectMapper objectMapper;
    private final AgentReasoningProperties properties;

    @Autowired
    public AgentReasoningVerifier(LlmClientService llmClient, ObjectMapper objectMapper,
                                  AgentReasoningProperties properties) {
        this(messages -> llmClient.chat(messages, List.of(), 0.0, true).content(),
                objectMapper, properties);
    }

    AgentReasoningVerifier(ModelCaller caller, ObjectMapper objectMapper, boolean enabled) {
        this(caller, objectMapper, propertiesOf(enabled));
    }

    private AgentReasoningVerifier(ModelCaller caller, ObjectMapper objectMapper,
                                   AgentReasoningProperties properties) {
        this.caller = caller;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    private static AgentReasoningProperties propertiesOf(boolean enabled) {
        AgentReasoningProperties properties = new AgentReasoningProperties();
        properties.setVerifyEnabled(enabled);
        return properties;
    }

    private boolean enabled() {
        return properties.isVerifyEnabled();
    }

    /**
     * 复核结果。
     *
     * @param passed  是否可以直接交付
     * @param issues  发现的问题；通过时为空
     * @param revised 可采纳的修订稿；为空表示保持原答复
     */
    public record Verdict(boolean passed, List<String> issues, String revised) {

        static Verdict skip() {
            return new Verdict(true, List.of(), null);
        }
    }

    /**
     * 复核一条答复。
     *
     * @param question  用户原问题
     * @param results   本轮工具返回（作为唯一事实来源）
     * @param draft     待复核答复
     * @param factCheck 生成后已有的数字校验结果，可为空
     * @param role      当前角色，用于沿用同一套口吻约束
     * @return 复核结论；功能关闭、无证据或异常时返回「通过且不修订」
     */
    public Verdict verify(String question, List<Map<String, Object>> results, String draft,
                          GroundingGuard.Check factCheck, AgentRole.Role role) {
        if (!enabled() || caller == null || draft == null || draft.isBlank()
                || results == null || results.isEmpty()) {
            return Verdict.skip();
        }
        try {
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.<String, Object>of("role", "system",
                    "content", AgentPrompt.verifier() + AgentRole.promptSuffix(role)));
            String evidence = abbreviate(objectMapper.writeValueAsString(results), EVIDENCE_MAX_CHARS);
            String user = "用户问题：" + question
                    + "\n答复草稿：" + draft
                    + "\n数字校验：" + (factCheck == null ? "未执行" : factCheck.text())
                    + "\n工具证据：" + evidence;
            messages.add(Map.<String, Object>of("role", "user", "content", user));

            Verdict parsed = parse(caller.complete(messages));
            if (parsed.revised() == null) {
                return parsed;
            }
            String revised = parsed.revised().trim();
            if (revised.length() > REVISED_MAX_CHARS) {
                return new Verdict(false, append(parsed.issues(), "修订稿超长，未采纳"), null);
            }
            GroundingGuard.Check next = GroundingGuard.check(revised, results);
            if (worse(next, factCheck)) {
                return new Verdict(false, append(parsed.issues(), "修订稿未通过数字校验，未采纳"), null);
            }
            return new Verdict(false, parsed.issues(), revised);
        } catch (Exception e) {
            log.debug("答复自检跳过：{}", e.getMessage());
            return Verdict.skip();
        }
    }

    /**
     * 解析复核器返回的 JSON。允许模型把 JSON 包在 ```json 代码块或解释性文字里，
     * 只取第一个 {@code {} 到最后一个 {@code }} 之间的内容。
     */
    static Verdict parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new Verdict(false, List.of("复核结果为空"), null);
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return new Verdict(false, List.of("复核结果无法解析"), null);
        }
        try {
            JsonNode node = PARSER.readTree(raw.substring(start, end + 1));
            boolean passed = node.path("pass").asBoolean(false)
                    || "pass".equalsIgnoreCase(node.path("verdict").asText(""));
            List<String> issues = new ArrayList<>();
            JsonNode list = node.path("issues");
            if (list.isArray()) {
                for (JsonNode item : list) {
                    String text = item.asText("");
                    if (!text.isBlank()) {
                        issues.add(text.trim());
                    }
                }
            } else if (!list.asText("").isBlank()) {
                issues.add(list.asText().trim());
            }
            if (passed) {
                return new Verdict(true, issues, null);
            }
            String revised = node.path("revised").asText("");
            return new Verdict(false, issues, revised.isBlank() ? null : revised.trim());
        } catch (Exception e) {
            return new Verdict(false, List.of("复核结果无法解析"), null);
        }
    }

    /**
     * 修订稿是否让事实校验变差。
     * <p>
     * 与定稿链路的 improved 同口径：两类问题（无出处、挂错指标）一起算；
     * 修订后仍能保持原水平（或更好）才允许替换。
     */
    private static boolean worse(GroundingGuard.Check next, GroundingGuard.Check before) {
        if (next.grounded()) {
            return false;
        }
        if (before == null) {
            return true;
        }
        int nextBad = next.ungrounded().size() + next.misattributed().size();
        int beforeBad = before.ungrounded().size() + before.misattributed().size();
        return nextBad > beforeBad;
    }

    private static List<String> append(List<String> issues, String extra) {
        List<String> merged = new ArrayList<>(issues == null ? List.of() : issues);
        merged.add(extra);
        return merged;
    }

    private static String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}