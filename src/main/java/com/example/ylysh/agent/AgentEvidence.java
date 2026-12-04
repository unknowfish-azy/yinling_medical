package com.example.ylysh.agent;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具结果的可信元数据：这条数据从哪来、什么时候取的、有多大把握。
 * <p>
 * 数字校验只回答「答复里的数字有没有出处」，回答不了「出处本身靠不靠得住」：
 * 业务库查出来的依从率与知识库的一段科普、照片 OCR 的一次比对，可信度并不相同。
 * 这里把来源、取证时间、响应耗时、置信度随结果一起返回，前端可以标「实时 / 缓存 / 较早」，
 * 审计也能回溯「这条结论当时依据的是哪一次取数」。
 * <p>
 * 元数据放在工具结果的 {@code evidence} 键上，与 {@code summary + data} 平级，
 * 不塞进 {@code data}，避免改变既有对外契约。
 */
public final class AgentEvidence {

    public static final String KEY = "evidence";

    private static final DateTimeFormatter AS_OF = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String HIGH = "high";
    private static final String MEDIUM = "medium";
    private static final String LOW = "low";

    /**
     * @param source     数据来源：业务库 / IoT / 知识库 / OCR
     * @param asOf       取证时间
     * @param latencyMs  本次取数耗时
     * @param confidence 置信度：high / medium / low
     * @param cached     是否复用缓存结果
     */
    public record Evidence(String source, String asOf, long latencyMs, String confidence, boolean cached) {
    }

    private AgentEvidence() {
    }

    /** 给工具结果挂上可信元数据；结果为空时原样返回 */
    public static Map<String, Object> attach(Map<String, Object> result, String tool,
                                             long latencyMs, boolean cached) {
        if (result == null) {
            return null;
        }
        result.put(KEY, new Evidence(sourceOf(tool), LocalDateTime.now().format(AS_OF),
                Math.max(latencyMs, 0), confidenceOf(tool, result), cached));
        return result;
    }

    /** 失败结果：来源照旧，置信度明确标低，避免前端把「没查到」当成「没问题」 */
    public static Map<String, Object> failed(Map<String, Object> result, String tool, long latencyMs) {
        if (result == null) {
            return null;
        }
        result.put(KEY, new Evidence(sourceOf(tool), LocalDateTime.now().format(AS_OF),
                Math.max(latencyMs, 0), LOW, false));
        return result;
    }

    /**
     * 汇总本轮所有工具的可信元数据，供响应体展示与审计。
     * 同一工具的多次调用只保留最后一条，避免 ReAct 多轮把列表刷长。
     */
    public static List<Map<String, Object>> summarize(List<Map<String, Object>> results) {
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        Map<String, Map<String, Object>> byTool = new LinkedHashMap<>();
        for (Map<String, Object> result : results) {
            if (result == null || !(result.get(KEY) instanceof Evidence evidence)) {
                continue;
            }
            String tool = result.get("tool") == null ? "" : String.valueOf(result.get("tool"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tool", tool);
            row.put("source", evidence.source());
            row.put("asOf", evidence.asOf());
            row.put("latencyMs", evidence.latencyMs());
            row.put("confidence", evidence.confidence());
            row.put("cached", evidence.cached());
            byTool.put(tool, row);
        }
        return new ArrayList<>(byTool.values());
    }

    private static String sourceOf(String tool) {
        if (tool == null) {
            return "BUSINESS_DB";
        }
        if (tool.startsWith("knowledge.")) {
            return "KNOWLEDGE";
        }
        if (tool.startsWith("photo.")) {
            return "OCR";
        }
        if (tool.startsWith("device.") || tool.startsWith("location.")) {
            return "IOT";
        }
        return "BUSINESS_DB";
    }

    private static String confidenceOf(String tool, Map<String, Object> result) {
        String summary = result.get("summary") == null ? "" : String.valueOf(result.get("summary"));
        if (summary.startsWith("调用失败")) {
            return LOW;
        }
        // 知识库是人工整理的科普，不是该老人的实时记录，统一标中
        if (tool != null && tool.startsWith("knowledge.")) {
            return MEDIUM;
        }
        // 「还没有记录 / 没有找到 / 无法核验」这类回答本身没有可核验事实，标低
        if (summary.contains("还没有") || summary.contains("没有找到")
                || summary.contains("暂未") || summary.contains("无法")) {
            return LOW;
        }
        if (tool != null && tool.startsWith("photo.")) {
            return photoConfidence(result);
        }
        return HIGH;
    }

    private static String photoConfidence(Map<String, Object> result) {
        Object data = result.get("data");
        if (!(data instanceof Map<?, ?> map)) {
            return MEDIUM;
        }
        Object confidence = map.get("confidence");
        if (confidence instanceof Number number) {
            return number.intValue() >= 80 ? HIGH : MEDIUM;
        }
        return MEDIUM;
    }
}
