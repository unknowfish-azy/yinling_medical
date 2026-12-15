package com.example.ylysh.service.rag;

import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeProperties;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 召回校验器：对「相关性 / 完整性 / 可用性」做规则评估，决定采纳、改写重试或判不足。
 * <p>
 * 规则优先，是为了让每次决策都能解释、可单测；模型只在规则结论处于边界时复核一次，
 * 且<b>不得推翻高置信 ACCEPT</b>，避免为了一句「还可以更好」多付一次模型调用。
 * 关闭开关或兼容构造器下 {@link #disabled()} 永远 ACCEPT，行为与升级前一致。
 */
@Slf4j
@Component
public class RagRetrievalValidator {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** 高置信阈值：达到它就不允许模型复核推翻 */
    private static final double HIGH_CONFIDENCE = 0.6;
    /** 边界下界：相关性在此区间才值得复核 */
    private static final double BORDERLINE_LOW = 0.3;

    private final LlmClientService llmClient;
    private final RagAgenticProperties agenticProperties;
    private final KnowledgeProperties knowledgeProperties;
    private final boolean disabled;

    @Value("${care.rag.agentic.enabled:true}")
    private boolean agenticEnabled = true;

    /** 证据覆盖率下限：关键实体被命中条目覆盖的比例低于该值时判为证据不足 */
    @Value("${care.rag.refusal.min-coverage:0.5}")
    private double refusalMinCoverage = 0.5;

    /** 拒答模式：safe-refuse 走安全拒答；其它值（如 off）不因覆盖率拒答 */
    @Value("${care.rag.refusal.mode:safe-refuse}")
    private String refusalMode = "safe-refuse";

    @Autowired
    public RagRetrievalValidator(LlmClientService llmClient,
                                 RagAgenticProperties agenticProperties,
                                 KnowledgeProperties knowledgeProperties) {
        this.llmClient = llmClient;
        this.agenticProperties = agenticProperties;
        this.knowledgeProperties = knowledgeProperties;
        this.disabled = false;
    }

    /** 测试用：直接给定是否启用模型复核 */
    RagRetrievalValidator(LlmClientService llmClient, boolean llmValidate) {
        this(llmClient, propertiesOf(llmValidate), knowledgePropertiesOf(0.35));
    }

    private RagRetrievalValidator() {
        this.llmClient = null;
        this.agenticProperties = propertiesOf(false);
        this.knowledgeProperties = knowledgePropertiesOf(0.35);
        this.disabled = true;
    }

    private static RagAgenticProperties propertiesOf(boolean llmValidate) {
        RagAgenticProperties properties = new RagAgenticProperties();
        properties.setLlmValidate(llmValidate);
        return properties;
    }

    private static KnowledgeProperties knowledgePropertiesOf(double semanticMin) {
        KnowledgeProperties properties = new KnowledgeProperties();
        properties.setSemanticMin(semanticMin);
        return properties;
    }

    private boolean llmValidate() {
        return agenticProperties.isLlmValidate();
    }

    private double semanticMin() {
        double value = knowledgeProperties.getSemanticMin();
        return value > 0 ? value : 0.35;
    }

    /** 关闭态：永远采纳，不判跳过、不改写 */
    public static RagRetrievalValidator disabled() {
        return new RagRetrievalValidator();
    }

    /**
     * 评估一次召回。
     *
     * @param question 用户原问题
     * @param hits     融合后的命中（含图谱补充条目）
     * @param graph    图谱检索结果
     * @param plan     检索计划（提供改写候选）
     */
    public Verdict evaluate(String question, List<Map<String, Object>> hits,
                            GraphRetriever.Result graph, RagQueryPlanner.Plan plan) {
        if (disabled) {
            return new Verdict(Action.ACCEPT, new Metrics(1, 1, 1), List.of(), "", "fallback",
                    "自主检索关闭，默认采纳召回结果", "DISABLED", 1.0);
        }
        if (!agenticEnabled) {
            return new Verdict(Action.ACCEPT, new Metrics(1, 1, 1), List.of(), "", "fallback",
                    "自主检索开关关闭，默认采纳召回结果", "AGENTIC_OFF", 1.0);
        }
        List<Map<String, Object>> safeHits = hits == null ? List.of() : hits;
        GraphRetriever.Result safeGraph = graph == null ? GraphRetriever.Result.EMPTY : graph;
        double relevance = relevance(safeHits, safeGraph);
        double completeness = completeness(safeHits, safeGraph);
        double usability = usability(safeHits);
        List<String> issues = issues(safeHits, safeGraph, relevance, usability);
        double coverage = evidenceCoverage(safeHits, plan);

        String candidate = rewriteCandidate(question, plan, safeGraph);
        // 证据覆盖率不足：关键实体没有被命中内容覆盖，判为证据不足（安全拒答）
        boolean lowCoverage = "safe-refuse".equalsIgnoreCase(refusalMode)
                && coverage < refusalMinCoverage - 1e-9;
        Action action;
        if (lowCoverage) {
            action = Action.INSUFFICIENT;
            issues = new ArrayList<>(issues);
            issues.add("问题关键实体未被召回内容覆盖（覆盖率 " + coverage + "）");
        } else if (!safeHits.isEmpty() && relevance >= BORDERLINE_LOW) {
            action = Action.ACCEPT;
        } else if (candidate != null) {
            action = Action.REWRITE;
        } else {
            action = Action.INSUFFICIENT;
        }
        String source = "rule";
        String rewritten = action == Action.REWRITE ? candidate : "";
        String reasonCode = resolveReasonCode(action, relevance, coverage, safeHits, lowCoverage);
        String decisionReason = resolveDecisionReason(action, safeHits);

        boolean borderline = llmValidate() && llmAvailable()
                && ((action == Action.ACCEPT && relevance < HIGH_CONFIDENCE)
                || (action == Action.INSUFFICIENT && candidate != null && !lowCoverage));
        if (borderline) {
            Verdict model = review(question, safeHits, safeGraph);
            if (model != null) {
                source = "llm";
                // 高置信 ACCEPT 不允许被推翻
                if (action == Action.ACCEPT && relevance >= HIGH_CONFIDENCE) {
                    return new Verdict(action, new Metrics(relevance, completeness, usability),
                            issues, "", source, decisionReason, reasonCode, coverage);
                }
                if (!model.action().equals(Action.ACCEPT)) {
                    String modelRewrite = model.rewrittenQuery().isBlank()
                            ? candidate : model.rewrittenQuery();
                    Action next = model.action() == Action.INSUFFICIENT || modelRewrite == null
                            ? Action.INSUFFICIENT : Action.REWRITE;
                    if (next == Action.REWRITE && (modelRewrite == null || modelRewrite.isBlank())) {
                        next = Action.INSUFFICIENT;
                    }
                    return new Verdict(next, new Metrics(relevance, completeness, usability),
                            model.issues().isEmpty() ? issues : model.issues(),
                            next == Action.REWRITE ? modelRewrite : "", source,
                            resolveDecisionReason(next, safeHits),
                            resolveReasonCode(next, relevance, coverage, safeHits, lowCoverage),
                            coverage);
                }
            }
        }
        return new Verdict(action, new Metrics(relevance, completeness, usability), issues,
                rewritten, source, decisionReason, reasonCode, coverage);
    }

    /**
     * 证据覆盖率：规划器给出的关键实体提示中，有多少能在命中条目的标题/正文/标签里找到。
     * <p>
     * 实体提示为空时无法判断，按 1.0 处理（不因缺信息误拒答）。
     */
    private double evidenceCoverage(List<Map<String, Object>> hits, RagQueryPlanner.Plan plan) {
        List<String> keys = new ArrayList<>();
        if (plan != null && plan.entityHints() != null) {
            keys.addAll(plan.entityHints());
        }
        if (keys.isEmpty()) {
            return 1.0;
        }
        Set<String> corpus = new LinkedHashSet<>();
        for (Map<String, Object> hit : hits) {
            corpus.add(text(hit.get("title")).toLowerCase());
            corpus.add(text(hit.get("content")).toLowerCase());
            Object tags = hit.get("tags");
            if (tags instanceof List<?> list) {
                for (Object tag : list) {
                    corpus.add(text(tag).toLowerCase());
                }
            }
        }
        int covered = 0;
        for (String key : keys) {
            String needle = key.toLowerCase();
            if (needle.isEmpty()) {
                continue;
            }
            for (String text : corpus) {
                if (text.contains(needle)) {
                    covered++;
                    break;
                }
            }
        }
        return round((double) covered / keys.size());
    }

    /** 理由码：把「为什么采纳/改写/拒答」结构化，便于轨迹查询与离线复盘 */
    private String resolveReasonCode(Action action, double relevance, double coverage,
                                     List<Map<String, Object>> hits, boolean lowCoverage) {
        switch (action) {
            case ACCEPT:
                return relevance >= HIGH_CONFIDENCE ? "HIGH_RELEVANCE" : "RELEVANCE_OK";
            case REWRITE:
                return relevance < BORDERLINE_LOW ? "LOW_RELEVANCE" : "ENTITY_MISSING";
            case INSUFFICIENT:
            default:
                if (lowCoverage) {
                    return "LOW_COVERAGE";
                }
                if (hits == null || hits.isEmpty()) {
                    return "NO_RECALL";
                }
                return "LOW_RELEVANCE";
        }
    }

    /** 可读的决策理由，写入轨迹供人工复盘 */
    private String resolveDecisionReason(Action action, List<Map<String, Object>> hits) {
        switch (action) {
            case ACCEPT:
                return "召回相关性达标，直接采纳";
            case REWRITE:
                return "相关性不足但存在可改写候选，重试一次";
            case INSUFFICIENT:
            default:
                if (hits == null || hits.isEmpty()) {
                    return "没有召回任何知识条目，安全拒答";
                }
                return "召回证据不足以覆盖问题关键实体，安全拒答";
        }
    }

    /** 相关性：exact / 语义分 / 图谱路径三者取最高；图谱命中至少 0.6 */
    private double relevance(List<Map<String, Object>> hits, GraphRetriever.Result graph) {
        double best = 0;
        for (Map<String, Object> hit : hits) {
            if (Boolean.TRUE.equals(hit.get("exact"))) {
                best = Math.max(best, 0.95);
            }
            double semantic = number(hit.get("semantic"));
            if (semantic > 1) {
                semantic = semantic / 100.0;
            }
            if (semantic >= semanticMin()) {
                best = Math.max(best, semantic);
            }
            double score = number(hit.get("score"));
            if (score > 0) {
                best = Math.max(best, Math.min(score / 100.0, 0.7));
            }
        }
        if (!graph.empty()) {
            best = Math.max(best, 0.6);
        }
        return round(best);
    }

    /** 完整性：正文有效比例 + 图谱种子覆盖率；多概念同时到达同一 chunk 加分 */
    private double completeness(List<Map<String, Object>> hits, GraphRetriever.Result graph) {
        if (hits.isEmpty()) {
            return 0;
        }
        int usableContent = 0;
        for (Map<String, Object> hit : hits) {
            if (text(hit.get("content")).length() >= 30) {
                usableContent++;
            }
        }
        double contentRatio = usableContent / (double) hits.size();
        if (graph.empty()) {
            return round(contentRatio);
        }
        Set<String> reached = new LinkedHashSet<>();
        boolean multiConcept = false;
        for (GraphRetriever.ScoredChunk scored : graph.chunks()) {
            reached.addAll(scored.matchedEntities());
            if (scored.seedCount() >= 2) {
                multiConcept = true;
            }
        }
        double coverage = graph.seeds().isEmpty() ? 0
                : Math.min(1.0, reached.size() / (double) graph.seeds().size());
        if (multiConcept) {
            coverage = Math.min(1.0, coverage + 0.2);
        }
        return round(0.6 * contentRatio + 0.4 * coverage);
    }

    /** 可用性：有来源、未过期、正文不少于 30 字 */
    private double usability(List<Map<String, Object>> hits) {
        if (hits.isEmpty()) {
            return 0;
        }
        int usable = 0;
        for (Map<String, Object> hit : hits) {
            boolean sourced = !text(hit.get("source")).isEmpty() || !text(hit.get("issuer")).isEmpty();
            boolean stale = Boolean.TRUE.equals(hit.get("stale"));
            if (sourced && !stale && text(hit.get("content")).length() >= 30) {
                usable++;
            }
        }
        return round(usable / (double) hits.size());
    }

    private List<String> issues(List<Map<String, Object>> hits, GraphRetriever.Result graph,
                                double relevance, double usability) {
        List<String> issues = new ArrayList<>();
        if (hits.isEmpty()) {
            issues.add("没有召回任何知识条目");
        }
        if (relevance < BORDERLINE_LOW) {
            issues.add("召回内容与问题相关性不足");
        }
        if (!graph.empty() && graph.pathCompleteness() < 1.0) {
            issues.add("部分图谱链路缺少原文证据");
        }
        if (usability < 0.5) {
            issues.add("命中条目缺少来源或正文过短");
        }
        return issues;
    }

    private String rewriteCandidate(String question, RagQueryPlanner.Plan plan,
                                    GraphRetriever.Result graph) {
        String normalized = RagQueryPlanner.normalize(question);
        if (plan != null) {
            for (String query : plan.queries()) {
                String clean = query == null ? "" : query.trim();
                if (!clean.isEmpty() && !RagQueryPlanner.normalize(clean).equals(normalized)) {
                    return clean.length() > 60 ? clean.substring(0, 60) : clean;
                }
            }
        }
        String expanded = graph.expandedQuery(question == null ? "" : question);
        if (expanded != null && !expanded.isBlank()
                && !RagQueryPlanner.normalize(expanded).equals(normalized)) {
            return expanded.length() > 60 ? expanded.substring(0, 60) : expanded;
        }
        return null;
    }

    /** 边界复核：只输出 JSON，解析失败返回 null（保持规则结论） */
    private Verdict review(String question, List<Map<String, Object>> hits,
                           GraphRetriever.Result graph) {
        try {
            StringBuilder context = new StringBuilder();
            int index = 1;
            for (Map<String, Object> hit : hits) {
                context.append(index++).append(".《").append(text(hit.get("title"))).append("》")
                        .append(abbreviate(text(hit.get("content")), 60)).append('\n');
            }
            for (GraphRetriever.ScoredChunk scored : graph.chunks()) {
                context.append("- 图谱关联《").append(scored.chunk().title()).append("》")
                        .append(scored.matchedEntities()).append('\n');
            }
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", RagPrompt.validator()));
            messages.add(Map.of("role", "user", "content",
                    "用户问题：" + question + "\n已召回：\n" + context));
            String reply = llmClient.chat(messages, List.of(), 0.0, true).content();
            JsonNode root = readJson(reply);
            if (root == null) {
                return null;
            }
            boolean sufficient = root.path("sufficient").asBoolean(true);
            String rewritten = root.path("rewrittenQuery").asText("").trim();
            String missing = root.path("missing").asText("").trim();
            List<String> issues = missing.isEmpty() ? List.of() : List.of(missing);
            return new Verdict(sufficient ? Action.ACCEPT : Action.REWRITE,
                    new Metrics(0, 0, 0), issues, rewritten, "llm");
        } catch (Exception e) {
            log.debug("召回校验模型调用失败，保持规则结论：{}", e.getMessage());
            return null;
        }
    }

    private static JsonNode readJson(String reply) {
        if (reply == null || reply.isBlank()) {
            return null;
        }
        String text = reply.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return MAPPER.readTree(text.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private boolean llmAvailable() {
        try {
            return llmClient != null && llmClient.isAvailable();
        } catch (Exception e) {
            return false;
        }
    }

    private static double number(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String abbreviate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }

    /** 校验动作：采纳 / 改写重试 / 判不足 */
    public enum Action {
        ACCEPT, REWRITE, INSUFFICIENT
    }

    /** 三项指标：相关性、完整性、可用性，取值 0~1 */
    public record Metrics(double relevance, double completeness, double usability) {
    }

    /** 校验结论：动作、指标、问题清单、改写建议、来源与决策理由 */
    public record Verdict(Action action, Metrics metrics, List<String> issues,
                          String rewrittenQuery, String source,
                          String decisionReason, String reasonCode, double coverage) {

        /** 兼容构造：不带决策理由与覆盖率时，理由为空、覆盖率按 1.0（不影响既有调用方） */
        public Verdict(Action action, Metrics metrics, List<String> issues,
                       String rewrittenQuery, String source) {
            this(action, metrics, issues, rewrittenQuery, source, "", "", 1.0);
        }

        public Verdict {
            issues = issues == null ? List.of() : List.copyOf(issues);
            rewrittenQuery = rewrittenQuery == null ? "" : rewrittenQuery;
            source = source == null ? "rule" : source;
            decisionReason = decisionReason == null ? "" : decisionReason;
            reasonCode = reasonCode == null ? "" : reasonCode;
        }
    }
}
