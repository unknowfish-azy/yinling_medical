package com.example.ylysh.service.rag;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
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
 * 检索规划器：由模型判断「要不要检索、检索什么」，规则做兜底与覆盖。
 * <p>
 * 设计取舍：
 * <ul>
 *   <li>模型调用走轻量通道（4 参 {@code chat(..., true)}），与答复复核使用的主模型分开，
 *       既省开销，也不会干扰既有「一次生成调用」的边界测试；</li>
 *   <li>寒暄/致谢不检索，避免把「你好」也打进向量库；模型误判跳过时，只要命中词表医疗实体就强制覆盖为检索；</li>
 *   <li>任何解析失败/超时都回退规则，问答主链路不因规划器不可用而中断；</li>
 *   <li>{@link #disabled()} 永远 RETRIEVE，保证关闭开关或兼容构造器下行为与升级前一致。</li>
 * </ul>
 */
@Slf4j
@Component
public class RagQueryPlanner {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_QUERIES = 3;
    private static final int MAX_QUERY_CHARS = 60;
    private static final int MAX_ENTITY_HINTS = 5;

    /** 纯寒暄/致谢：没有检索价值，直接走引导语 */
    private static final Set<String> SKIP_WORDS = Set.of(
            "你好", "您好", "谢谢", "谢谢你", "在吗", "在不在", "在么", "你是谁", "早上好",
            "晚上好", "中午好", "再见", "拜拜", "好的", "嗯", "恩", "哈哈", "收到", "嗨",
            "hello", "hi", "thanks", "thankyou");

    private final LlmClientService llmClient;
    private final CareKnowledgeService knowledge;
    private final RagAgenticProperties properties;
    private final boolean disabled;

    @Value("${care.rag.agentic.enabled:true}")
    private boolean agenticEnabled = true;

    /** 意图分类总开关；关闭时一律按单一事实型处理，扩路行为与升级前一致 */
    @Value("${care.rag.query-intent.enabled:true}")
    private boolean queryIntentEnabled = true;

    /** 意图分类的模型兜底：默认关闭，规则优先，避免为分类多付一次模型调用 */
    @Value("${care.rag.query-intent.llm-classify:false}")
    private boolean llmClassify = false;

    @Autowired
    public RagQueryPlanner(LlmClientService llmClient, CareKnowledgeService knowledge,
                           RagAgenticProperties properties) {
        this.llmClient = llmClient;
        this.knowledge = knowledge;
        this.properties = properties;
        this.disabled = false;
    }

    /** 测试用：直接给定是否启用模型规划 */
    RagQueryPlanner(LlmClientService llmClient, CareKnowledgeService knowledge, boolean llmPlan) {
        this(llmClient, knowledge, propertiesOf(llmPlan));
    }

    /** 测试用：默认开启模型规划 */
    RagQueryPlanner(LlmClientService llmClient, CareKnowledgeService knowledge) {
        this(llmClient, knowledge, true);
    }

    private RagQueryPlanner() {
        this.llmClient = null;
        this.knowledge = null;
        this.properties = propertiesOf(false);
        this.disabled = true;
    }

    private static RagAgenticProperties propertiesOf(boolean llmPlan) {
        RagAgenticProperties properties = new RagAgenticProperties();
        properties.setLlmPlan(llmPlan);
        return properties;
    }

    private boolean llmPlan() {
        return properties.isLlmPlan();
    }

    /** 关闭态：永远检索原问题，行为与升级前一致 */
    public static RagQueryPlanner disabled() {
        return new RagQueryPlanner();
    }

    public Plan plan(String question) {
        String query = question == null ? "" : question.trim();
        String normalized = normalize(query);
        if (query.isEmpty() || normalized.length() < 2) {
            return new Plan(false, "问题过短或没有有效文字，跳过检索", List.of(), List.of(), "rule");
        }
        List<String> hints = entityHints(query);
        Intent intent = classifyIntent(query);
        boolean lexiconHit = !hints.isEmpty() || containsLexiconKeyword(normalized);
        if (disabled) {
            return new Plan(true, "自主检索已关闭，默认检索原问题", List.of(query), hints, "fallback",
                    Intent.SINGLE_FACT);
        }
        if (!agenticEnabled) {
            return new Plan(true, "自主检索开关关闭，默认检索原问题", List.of(query), hints, "fallback",
                    Intent.SINGLE_FACT);
        }
        boolean ruleRetrieve = lexiconHit || normalized.length() >= 4;
        boolean greeting = isGreeting(normalized);
        if (greeting && !lexiconHit) {
            return new Plan(false, "寒暄/致谢，无需检索知识库", List.of(), hints, "rule", intent);
        }
        if (!llmPlan() || !modelAvailable()) {
            return rulePlan(query, ruleRetrieve, "规则判断：", hints, intent);
        }
        try {
            String reply = llmClient.chat(messages(query), List.of(), 0.0, true).content();
            Plan plan = parse(reply, query, hints, intent);
            if (!plan.retrieve() && lexiconHit) {
                // 模型判跳过但问题命中医疗实体：以词表为准强制检索，避免「吃药出血」被当成闲聊
                return new Plan(true, "词表命中医疗实体，覆盖模型跳过判断：" + plan.reason(),
                        plan.queries().isEmpty() ? List.of(query) : plan.queries(), hints, "rule", intent);
            }
            return plan;
        } catch (Exception e) {
            log.debug("检索规划模型调用失败，回退规则：{}", e.getMessage());
            return rulePlan(query, ruleRetrieve, "模型不可用，规则兜底：", hints, intent);
        }
    }

    /**
     * 轻量意图分类：规则优先（关键词 + 多实体/多跳信号），可选模型兜底。
     * <p>
     * 默认关闭模型分类，避免为「这个问题要不要扩路」多付一次调用；
     * 规则判不准时保守落到 {@link Intent#SINGLE_FACT}，不扩路，保证行为可回滚。
     */
    private Intent classifyIntent(String question) {
        if (queryIntentEnabled && llmClassify) {
            Intent model = llmIntent(question);
            if (model != null) {
                return model;
            }
        }
        return ruleIntent(question);
    }

    private Intent ruleIntent(String question) {
        String text = question == null ? "" : question;
        // 联用/相互作用：多实体同时出现且存在机制关联，按多跳处理
        if (containsAny(text, "相互作用", "联用", "同服", "合用", "配伍", "一起", "同用")) {
            return Intent.MULTI_HOP;
        }
        if (containsAny(text, "对比", "区别", "差别", "比较", "还是", "哪个", "哪些")) {
            return Intent.COMPARE;
        }
        List<String> hints = entityHints(text);
        if (hints.size() >= 2) {
            return Intent.MULTI_HOP;
        }
        if (!hints.isEmpty()
                && containsAny(text, "为什么", "原因", "机制", "关系", "影响", "导致", "引起")) {
            return Intent.MULTI_HOP;
        }
        return Intent.SINGLE_FACT;
    }

    /** 模型兜底分类：解析失败或未配置模型时返回 {@code null}，由规则接管 */
    private Intent llmIntent(String question) {
        try {
            if (!modelAvailable()) {
                return null;
            }
            String reply = llmClient.chat(messages(question), List.of(), 0.0, true).content();
            JsonNode root = readJson(reply);
            if (root == null) {
                return null;
            }
            String value = root.path("intent").asText("").trim();
            for (Intent intent : Intent.values()) {
                if (intent.name().equalsIgnoreCase(value)) {
                    return intent;
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean containsAny(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private Plan rulePlan(String query, boolean retrieve, String prefix, List<String> hints,
                          Intent intent) {
        if (!retrieve) {
            return new Plan(false, prefix + "未命中知识词且问题过短，跳过检索", List.of(), hints, "rule",
                    intent);
        }
        List<String> queries = new ArrayList<>();
        queries.add(query);
        for (String expansion : expansions(query)) {
            addQuery(queries, expansion, query);
        }
        return new Plan(true, prefix + "命中知识词/长度足够，执行检索", queries, hints, "rule", intent);
    }

    private Plan parse(String reply, String query, List<String> hints, Intent intent) {
        JsonNode root = readJson(reply);
        if (root == null) {
            return rulePlan(query, true, "模型输出无法解析，规则兜底：", hints, intent);
        }
        boolean retrieve = root.path("retrieve").asBoolean(true);
        String reason = root.path("reason").asText("").trim();
        if (reason.isEmpty()) {
            reason = retrieve ? "模型判断需要检索" : "模型判断无需检索";
        }
        List<String> queries = new ArrayList<>();
        queries.add(query);
        for (JsonNode item : root.path("queries")) {
            addQuery(queries, item.asText("").trim(), query);
        }
        List<String> entities = new ArrayList<>(hints);
        for (JsonNode item : root.path("entities")) {
            String name = item.asText("").trim();
            if (name.length() >= 2 && !entities.contains(name)) {
                entities.add(name);
            }
        }
        return new Plan(retrieve, reason, List.copyOf(queries), List.copyOf(entities), "llm", intent);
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

    private static void addQuery(List<String> queries, String candidate, String original) {
        String clean = candidate == null ? "" : candidate.trim();
        if (clean.isEmpty() || clean.equals(original) || queries.contains(clean)
                || queries.size() >= MAX_QUERIES) {
            return;
        }
        queries.add(clean.length() > MAX_QUERY_CHARS ? clean.substring(0, MAX_QUERY_CHARS) : clean);
    }

    private List<String> expansions(String query) {
        try {
            KnowledgeLexicon lexicon = knowledge == null ? null : knowledge.lexiconSnapshot();
            if (lexicon == null) {
                return List.of();
            }
            return lexicon.queryExpansions(normalize(query));
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<String> entityHints(String query) {
        try {
            KnowledgeLexicon lexicon = knowledge == null ? null : knowledge.lexiconSnapshot();
            if (lexicon == null) {
                return List.of();
            }
            List<String> hints = new ArrayList<>();
            for (KnowledgeLexicon.EntityRule rule : lexicon.entities()) {
                for (String alias : rule.aliases()) {
                    if (alias.length() >= 2 && query.contains(alias)) {
                        if (!hints.contains(rule.name())) {
                            hints.add(rule.name());
                        }
                        break;
                    }
                }
                if (hints.size() >= MAX_ENTITY_HINTS) {
                    break;
                }
            }
            return hints;
        } catch (Exception e) {
            return List.of();
        }
    }

    private boolean containsLexiconKeyword(String normalized) {
        try {
            KnowledgeLexicon lexicon = knowledge == null ? null : knowledge.lexiconSnapshot();
            if (lexicon == null) {
                return false;
            }
            for (String word : lexicon.keywordUniverse()) {
                if (word.length() >= 2 && normalized.contains(word)) {
                    return true;
                }
            }
        } catch (Exception e) {
            return false;
        }
        return false;
    }

    private static boolean isGreeting(String normalized) {
        return SKIP_WORDS.contains(normalized) || SKIP_WORDS.contains(
                normalized.replace("！", "").replace("!", "").replace("。", ""));
    }

    private boolean modelAvailable() {
        try {
            return llmClient != null && llmClient.isAvailable();
        } catch (Exception e) {
            return false;
        }
    }

    private static List<Map<String, Object>> messages(String question) {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", RagPrompt.planner()));
        messages.add(Map.of("role", "user", "content", "用户问题：" + question));
        return messages;
    }

    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                result.append(Character.toLowerCase(c));
            }
        }
        return result.toString();
    }

    /**
     * 问题意图：决定 Multi-Query 是否需要扩路。
     * <ul>
     *   <li>{@link #SINGLE_FACT} 单一事实型：一个问题只指向一个知识点，扩路收益低且增加噪声，不扩路；</li>
     *   <li>{@link #COMPARE} 对比型：需要在若干候选之间比较，扩路有助于覆盖对立面；</li>
     *   <li>{@link #MULTI_HOP} 多跳关联型：问题横跨多个实体/机制，扩路用于补齐缺失的一跳。</li>
     * </ul>
     */
    public enum Intent {
        SINGLE_FACT, COMPARE, MULTI_HOP
    }

    /**
     * 检索计划：是否检索、依据、检索词（原问题永远排第一）、实体提示与问题意图。
     */
    public record Plan(boolean retrieve, String reason, List<String> queries,
                       List<String> entityHints, String source, Intent intent) {

        /** 兼容构造：未显式给出意图时按单一事实型处理，扩路行为与升级前一致 */
        public Plan(boolean retrieve, String reason, List<String> queries,
                    List<String> entityHints, String source) {
            this(retrieve, reason, queries, entityHints, source, Intent.SINGLE_FACT);
        }

        public Plan {
            queries = queries == null ? List.of() : List.copyOf(queries);
            entityHints = entityHints == null ? List.of() : List.copyOf(entityHints);
            if (intent == null) {
                intent = Intent.SINGLE_FACT;
            }
        }

        public String reason() {
            return reason == null ? "" : reason;
        }

        public String source() {
            return source == null ? "rule" : source;
        }

        @Override
        public Intent intent() {
            return intent == null ? Intent.SINGLE_FACT : intent;
        }
    }
}
