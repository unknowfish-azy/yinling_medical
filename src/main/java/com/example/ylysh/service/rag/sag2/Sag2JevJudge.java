package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.service.LlmClientService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * SAG2 JEV（Judge-Evidence）判定（P1-3）。
 * <p>
 * 复用 {@code agent.llm.light-model} 轻量模型，对一轮粗召回的候选段落逐条判定
 * 「是否为该问题的有效证据」，并抽取可用于下一跳扩词的关键词。
 * </p>
 * <p>
 * 降级策略：模型不可用、超时或返回无法解析时，
 * </p>
 * <ul>
 *   <li>{@code degrade-on-failure=true}（默认）：整轮候选全部保留，置信度给 0.5，仅按词法排序；</li>
 *   <li>{@code degrade-on-failure=false}：整轮判为无效证据，交由上层走 INSUFFICIENT 拒答，不臆造。</li>
 * </ul>
 * 两种情况都会在 {@link JudgeResult#degraded()} 上留痕，写进检索轨迹。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Sag2JevJudge {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int CONTENT_PREVIEW_CHARS = 220;
    private static final double DEGRADED_CONFIDENCE = 0.5;

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "sag2-jev");
        thread.setDaemon(true);
        return thread;
    });

    private final LlmClientService llmClient;
    private final Sag2Properties properties;

    /**
     * 判定一轮候选。
     *
     * @param question 用户原问题
     * @param hits     本轮粗召回命中
     * @return 每个 chunk_id 的判定结果 + 是否发生降级
     */
    public JudgeResult judge(String question, List<Sag2IndexStore.Sag2Hit> hits) {
        if (hits == null || hits.isEmpty()) {
            return new JudgeResult(Map.of(), false);
        }
        if (!llmClient.isAvailable()) {
            return degraded(hits);
        }
        try {
            return CompletableFuture
                    .supplyAsync(() -> callModel(question, hits), EXECUTOR)
                    .get(properties.getJev().getTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            log.warn("SAG2 JEV 判定超时（{}ms），降级处理", properties.getJev().getTimeoutMs());
            return degraded(hits);
        } catch (Exception e) {
            log.warn("SAG2 JEV 判定失败，降级处理：{}", e.getMessage());
            return degraded(hits);
        }
    }

    private JudgeResult degraded(List<Sag2IndexStore.Sag2Hit> hits) {
        Map<String, Verdict> verdicts = new LinkedHashMap<>();
        if (properties.getJev().isDegradeOnFailure()) {
            for (Sag2IndexStore.Sag2Hit hit : hits) {
                verdicts.put(hit.chunkId(), new Verdict(true, DEGRADED_CONFIDENCE, List.of(), "jev-unavailable"));
            }
        }
        return new JudgeResult(verdicts, true);
    }

    private JudgeResult callModel(String question, List<Sag2IndexStore.Sag2Hit> hits) {
        StringBuilder user = new StringBuilder("用户问题：").append(question).append("\n候选段落：\n");
        for (int i = 0; i < hits.size(); i++) {
            Sag2IndexStore.Sag2Hit hit = hits.get(i);
            user.append(i + 1).append(". [").append(hit.chunkId()).append("] ")
                    .append(hit.title() == null ? "" : hit.title()).append("：")
                    .append(abbreviate(hit.content())).append('\n');
        }
        user.append("请逐条判断是否为有效证据，只输出 JSON 数组，元素格式："
                + "{\"chunkId\":\"...\",\"isEvidence\":true,\"confidence\":0.86,"
                + "\"keywords\":[\"...\"],\"reason\":\"...\"}");
        List<Map<String, Object>> messages = List.of(
                Map.of("role", "system", "content",
                        "你是知识证据判定器。判断每个候选段落能否作为回答用户问题的有效证据，"
                                + "并抽取可用于扩展检索的关键词。证据不足的段落必须判为 false。"),
                Map.of("role", "user", "content", user.toString()));
        String reply = llmClient.chat(messages, List.of(), 0.0, true).content();
        return parse(reply, hits);
    }

    /**
     * 解析模型返回：取第一个 {@code [} 到最后一个 {@code ]} 之间的数组，
     * 允许模型在 JSON 前后附带解释文字。缺少 chunkId 时按顺序回填。
     */
    static JudgeResult parse(String raw, List<Sag2IndexStore.Sag2Hit> hits) {
        if (raw == null || raw.isBlank()) {
            return new JudgeResult(Map.of(), true);
        }
        int start = raw.indexOf('[');
        if (start < 0) {
            return new JudgeResult(Map.of(), true);
        }
        // 括号配平找外层数组结尾：keywords 本身也是数组，用 lastIndexOf(']') 会把它当结尾截断
        int end = matchingBracket(raw, start);
        if (end < 0) {
            return new JudgeResult(Map.of(), true);
        }
        Map<String, Verdict> verdicts = new LinkedHashMap<>();
        try {
            JsonNode array = MAPPER.readTree(raw.substring(start, end + 1));
            if (!array.isArray()) {
                return new JudgeResult(Map.of(), true);
            }
            for (int i = 0; i < array.size(); i++) {
                JsonNode item = array.get(i);
                String chunkId = item.path("chunkId").asText("");
                if (chunkId.isBlank() && i < hits.size()) {
                    chunkId = hits.get(i).chunkId();
                }
                if (chunkId.isBlank()) {
                    continue;
                }
                boolean evidence = item.path("isEvidence").asBoolean(false)
                        || item.path("evidence").asBoolean(false);
                double confidence = clamp01(item.path("confidence").asDouble(evidence ? 0.7 : 0.0));
                List<String> keywords = new ArrayList<>();
                JsonNode words = item.path("keywords");
                if (words.isArray()) {
                    for (JsonNode word : words) {
                        String text = word.asText("");
                        if (!text.isBlank()) {
                            keywords.add(text.trim());
                        }
                    }
                }
                String reason = item.path("reason").asText("");
                verdicts.put(chunkId, new Verdict(evidence, confidence, keywords, reason));
            }
        } catch (Exception e) {
            log.warn("SAG2 JEV 结果解析失败：{}", e.getMessage());
            return new JudgeResult(Map.of(), true);
        }
        return new JudgeResult(verdicts, false);
    }

    /** 从 {@code start} 处的 {@code [} 起做括号配平，返回配对 {@code ]} 的下标；忽略字符串内的括号 */
    private static int matchingBracket(String raw, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static double clamp01(double value) {
        if (value < 0.0) {
            return 0.0;
        }
        return Math.min(1.0, value);
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= CONTENT_PREVIEW_CHARS ? text : text.substring(0, CONTENT_PREVIEW_CHARS) + "…";
    }

    /**
     * JEV 判定结果。
     *
     * @param evidence 是否为有效证据
     * @param confidence 置信度 0~1
     * @param keywords 可用于下一跳扩词的关键词
     * @param reason 判定理由
     */
    public record Verdict(boolean evidence, double confidence, List<String> keywords, String reason) {
    }

    /**
     * 一轮判定的整体结果。
     *
     * @param verdicts chunk_id → 判定
     * @param degraded 是否发生降级（模型不可用 / 超时 / 解析失败）
     */
    public record JudgeResult(Map<String, Verdict> verdicts, boolean degraded) {
    }
}
