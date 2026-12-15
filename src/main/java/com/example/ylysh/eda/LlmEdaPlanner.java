package com.example.ylysh.eda;

import com.example.ylysh.service.LlmClientService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 大模型规划器。输出受 JSON 结构约束，任何解析失败都抛 {@link EdaPlanException}，
 * 由 {@link EdaPlannerRouter} 回退到规则规划——规划失败不等于任务失败。
 */
@Slf4j
@Component
public class LlmEdaPlanner implements EdaPlanner {

    public static final String VERSION = "llm-v1";

    private final EdaToolCatalog catalog;
    private final LlmClientService llmClient;
    private final ObjectMapper objectMapper;
    private final EdaProperties edaProperties;

    public LlmEdaPlanner(EdaToolCatalog catalog,
                         LlmClientService llmClient,
                         ObjectMapper objectMapper,
                         EdaProperties edaProperties) {
        this.catalog = catalog;
        this.llmClient = llmClient;
        this.objectMapper = objectMapper;
        this.edaProperties = edaProperties;
    }

    @Override
    public EdaPlan plan(String question, EdaBudget budget, EdaRunConfig config) {
        if (question == null || question.isBlank()) {
            throw new EdaPlanException(EdaErrorCode.INVALID_INPUT, "问题不能为空");
        }
        budget.beforeModelCall();

        String appendix = config == null ? "" : config.promptAppendix();
        List<Map<String, Object>> messages = List.of(
                message("system", systemPrompt(appendix)),
                message("user", "可用工具：\n" + toolListText() + "\n\n老人/家属的问题：" + question
                        + "\n\n只输出 JSON，不要解释。"));

        LlmClientService.ChatResult result = llmClient.chat(messages, null, 0.1);
        String content = result == null ? "" : result.content();
        return parse(content);
    }

    private int maxSteps() {
        return Math.max(1, Math.min(8, edaProperties.getBudget().getMaxStepsPerTask()));
    }

    private String systemPrompt(String appendix) {
        String base = "你是家庭用药照护的决策规划器。把用户问题拆成不超过 " + maxSteps() + " 个工具调用。"
                + "只能使用给定工具名，不得编造参数；信息不足时可用工具默认参数。"
                + "只输出 JSON：{\"steps\":[{\"tool\":\"工具名\",\"args\":{}}]}。"
                + "问题涉及诊断结论、调整处方或停药时必须输出 {\"steps\":[]}。";
        return appendix == null || appendix.isBlank() ? base : base + "\n" + appendix.trim();
    }

    private String toolListText() {
        StringBuilder builder = new StringBuilder();
        for (EdaToolSpec spec : catalog.all()) {
            builder.append("- ").append(spec.name()).append("：").append(spec.title()).append('；')
                    .append(spec.tool().description());
            if (!spec.parameters().isEmpty()) {
                builder.append("；参数 ").append(spec.parameters().keySet());
            }
            builder.append('\n');
        }
        return builder.toString();
    }

    private static Map<String, Object> message(String role, String content) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("role", role);
        map.put("content", content);
        return map;
    }

    EdaPlan parse(String content) {
        JsonNode root = readJson(content);
        JsonNode stepsNode = root.path("steps");
        if (!stepsNode.isArray()) {
            throw new EdaPlanException(EdaErrorCode.PLAN_FAILED, "模型未返回 steps 数组");
        }
        List<EdaPlan.Step> steps = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int no = 1;
        for (Iterator<JsonNode> it = stepsNode.elements(); it.hasNext(); ) {
            JsonNode node = it.next();
            String toolName = node.path("tool").asText("").trim();
            EdaToolSpec spec = catalog.find(toolName).orElseThrow(() ->
                    new EdaPlanException(EdaErrorCode.PLAN_FAILED, "模型给出未注册工具：" + toolName));
            if (!seen.add(spec.name())) {
                continue;
            }
            if (steps.size() >= maxSteps()) {
                break;
            }
            Map<String, Object> args = objectMapper.convertValue(
                    node.path("args"), objectMapper.getTypeFactory()
                            .constructMapType(LinkedHashMap.class, String.class, Object.class));
            steps.add(new EdaPlan.Step(no++, spec.name(), catalog.sanitize(spec, args), spec.risk()));
        }
        return new EdaPlan("llm", VERSION, steps, steps.isEmpty() ? "模型判断无需调用工具" : "模型规划");
    }

    private JsonNode readJson(String content) {
        if (content == null || content.isBlank()) {
            throw new EdaPlanException(EdaErrorCode.PLAN_FAILED, "模型返回为空");
        }
        String text = content.trim();
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            int lastFence = text.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                text = text.substring(firstNewline + 1, lastFence).trim();
            }
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new EdaPlanException(EdaErrorCode.PLAN_FAILED, "模型输出不是 JSON");
        }
        try {
            return objectMapper.readTree(text.substring(start, end + 1));
        } catch (Exception e) {
            log.debug("规划 JSON 解析失败：{}", e.getMessage());
            throw new EdaPlanException(EdaErrorCode.PLAN_FAILED, "模型输出的 JSON 无法解析", e);
        }
    }
}
