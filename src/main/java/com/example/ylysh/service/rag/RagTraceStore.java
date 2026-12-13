package com.example.ylysh.service.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 检索决策轨迹：把每次问答「跳过/检索/改写/不足」的判断依据落库，供管理端复盘。
 * <p>
 * 轨迹是旁路能力：写失败只告警一次，不重试、不影响答复；表未迁移或开关关闭时静默跳过。
 * {@link #noop()} 供兼容构造器与单测使用，不触碰数据库。
 */
@Slf4j
@Component
public class RagTraceStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    @Value("${care.rag.agentic.trace-persist:true}")
    private boolean persist = true;

    /** 决策理由留痕开关：关闭时不写 decision_reason / reason_code，轨迹更短 */
    @Value("${care.rag.trace.decision-reason.enabled:true}")
    private boolean decisionReasonEnabled = true;

    private final boolean disabled;
    private final AtomicBoolean warned = new AtomicBoolean();

    @Autowired
    public RagTraceStore(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.disabled = false;
    }

    private RagTraceStore() {
        this.jdbc = null;
        this.objectMapper = null;
        this.disabled = true;
    }

    /** 关闭态：不做任何落库 */
    public static RagTraceStore noop() {
        return new RagTraceStore();
    }

    /** 写入一条轨迹；失败仅告警一次 */
    public void record(Trace trace) {
        if (disabled || !persist || trace == null) {
            return;
        }
        try {
            jdbc.update("INSERT INTO rag_retrieval_trace "
                            + "(request_id, scene, user_id, elder_id, question, normalized, decision, "
                            + "reason, source, attempt, queries_json, seeds_json, hit_titles_json, "
                            + "hit_details_json, validation_json, latency_ms, "
                            + "decision_reason, reason_code, "
                            + "prompt_tokens, completion_tokens, gen_model, gen_latency_ms, cost_units) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    trace.requestId(), trace.scene(), trace.userId(), trace.elderId(),
                    abbreviate(trace.question(), 500), abbreviate(trace.normalized(), 500),
                    trace.decision(), abbreviate(trace.reason(), 500), trace.source(),
                    Math.max(trace.attempt(), 1), json(trace.queries()), json(trace.seeds()),
                    json(trace.hitTitles()), json(trace.hitDetails()), json(trace.validation()),
                    trace.latencyMs(),
                    decisionReasonEnabled ? abbreviate(trace.decisionReason(), 500) : "",
                    decisionReasonEnabled ? abbreviate(trace.reasonCode(), 64) : "",
                    // 未走大模型或用量解析失败时留空，避免把 0 当成真实用量参与聚合
                    trace.promptTokens() > 0 ? trace.promptTokens() : null,
                    trace.completionTokens() > 0 ? trace.completionTokens() : null,
                    abbreviate(trace.genModel(), 64),
                    trace.genLatencyMs() > 0 ? trace.genLatencyMs() : null,
                    trace.costUnits() > 0 ? trace.costUnits() : null);
        } catch (Exception e) {
            if (warned.compareAndSet(false, true)) {
                log.warn("检索轨迹写入失败（后续同类失败不再提示）：{}", e.getMessage());
            }
        }
    }

    /** 管理端：近期轨迹，按时间倒序 */
    public List<Map<String, Object>> recent(int limit) {
        if (disabled) {
            return List.of();
        }
        int size = Math.max(1, Math.min(limit, 100));
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT request_id, scene, question, decision, reason, source, attempt, "
                            + "hit_details_json, validation_json, latency_ms, created_at, "
                            + "decision_reason, reason_code "
                            + "FROM rag_retrieval_trace ORDER BY id DESC LIMIT ?", size);
            List<Map<String, Object>> result = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("requestId", row.get("request_id"));
                item.put("scene", row.get("scene"));
                item.put("question", row.get("question"));
                item.put("decision", row.get("decision"));
                item.put("reason", row.get("reason"));
                item.put("source", row.get("source"));
                item.put("attempt", row.get("attempt"));
                item.put("hitDetails", parseJson(String.valueOf(row.get("hit_details_json"))));
                item.put("validation", parseJson(String.valueOf(row.get("validation_json"))));
                item.put("latencyMs", row.get("latency_ms"));
                item.put("createdAt", row.get("created_at"));
                item.put("decisionReason", row.get("decision_reason"));
                item.put("reasonCode", row.get("reason_code"));
                result.add(item);
            }
            return result;
        } catch (Exception e) {
            if (warned.compareAndSet(false, true)) {
                log.warn("检索轨迹读取失败：{}", e.getMessage());
            }
            return List.of();
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? List.of() : value);
        } catch (Exception e) {
            return "[]";
        }
    }

    private Object parseJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            return json;
        }
    }

    private static String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** 一次检索决策的完整快照 */
    public record Trace(String requestId, String scene, Long userId, Long elderId, String question,
                        String normalized, String decision, String reason, String source, int attempt,
                        List<String> queries, List<String> seeds, List<String> hitTitles,
                        Map<String, Object> validation, long latencyMs,
                        List<Map<String, Object>> hitDetails,
                        String decisionReason, String reasonCode, boolean refused, double coverage,
                        int promptTokens, int completionTokens, String genModel,
                        long genLatencyMs, double costUnits) {

        /**
         * 原口径构造：不带生成用量。检索轨迹先于成本归集存在，旧调用点与单测继续可用。
         */
        public Trace(String requestId, String scene, Long userId, Long elderId, String question,
                     String normalized, String decision, String reason, String source, int attempt,
                     List<String> queries, List<String> seeds, List<String> hitTitles,
                     Map<String, Object> validation, long latencyMs,
                     List<Map<String, Object>> hitDetails,
                     String decisionReason, String reasonCode, boolean refused, double coverage) {
            this(requestId, scene, userId, elderId, question, normalized, decision, reason, source,
                    attempt, queries, seeds, hitTitles, validation, latencyMs, hitDetails,
                    decisionReason, reasonCode, refused, coverage, 0, 0, "", 0, 0);
        }

        /** 补齐生成用量，返回一条新轨迹（轨迹本身不可变） */
        public Trace withUsage(int promptTokens, int completionTokens, String genModel,
                               long genLatencyMs, double costUnits) {
            return new Trace(requestId, scene, userId, elderId, question, normalized, decision, reason,
                    source, attempt, queries, seeds, hitTitles, validation, latencyMs, hitDetails,
                    decisionReason, reasonCode, refused, coverage,
                    promptTokens, completionTokens, genModel == null ? "" : genModel.trim(),
                    genLatencyMs, costUnits);
        }

        /** 兼容构造：不携带命中明细时按空处理 */
        public Trace(String requestId, String scene, Long userId, Long elderId, String question,
                     String normalized, String decision, String reason, String source, int attempt,
                     List<String> queries, List<String> seeds, List<String> hitTitles,
                     Map<String, Object> validation, long latencyMs,
                     List<Map<String, Object>> hitDetails) {
            this(requestId, scene, userId, elderId, question, normalized, decision, reason, source,
                    attempt, queries, seeds, hitTitles, validation, latencyMs, hitDetails,
                    "", "", false, 1.0);
        }

        /** 兼容构造：调用方不带命中明细时按空处理 */
        public Trace(String requestId, String scene, Long userId, Long elderId, String question,
                     String normalized, String decision, String reason, String source, int attempt,
                     List<String> queries, List<String> seeds, List<String> hitTitles,
                     Map<String, Object> validation, long latencyMs) {
            this(requestId, scene, userId, elderId, question, normalized, decision, reason, source,
                    attempt, queries, seeds, hitTitles, validation, latencyMs, List.of());
        }
    }
}
