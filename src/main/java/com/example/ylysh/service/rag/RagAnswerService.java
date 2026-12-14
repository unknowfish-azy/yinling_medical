package com.example.ylysh.service.rag;

import com.example.ylysh.agent.AgentPrompt;
import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import com.example.ylysh.service.multimodal.MediaChunk;
import com.example.ylysh.service.multimodal.MediaKind;
import com.example.ylysh.service.multimodal.MediaVectorStore;
import com.example.ylysh.service.rag.cache.RagSemanticCache;
import com.example.ylysh.service.rag.sag2.Sag2FactChecker;
import com.example.ylysh.service.rag.sag2.Sag2Retrieval;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * RAG 问答链路：规划 → 检索（关键词/向量/图谱）→ 召回校验 → 拼接上下文 → 强制依据上下文生成 → 溯源。
 * <p>
 * 与 {@link CareKnowledgeService#search} 的分工：检索负责「召回哪几条」，这里负责「怎么把召回内容
 * 交给模型、以及模型不听话时怎么办」。降幻觉不是靠提示词自觉，而是四道约束：
 * <ol>
 *   <li>模型只能看到编号切片与图谱关联摘要，看不到工具、页面或其他数据，堵住旁路信息；</li>
 *   <li>提示词明确「资料没有就不要写」，并由 {@link AgentReasoningVerifier} 复核一次；</li>
 *   <li>无命中时不调用生成模型，直接回答未收录——没有输入就没有编造空间；</li>
 *   <li>检索本身由 {@link RagQueryPlanner} 判断必要性、由 {@link RagRetrievalValidator} 判断
 *       召回是否够用，决策依据写入 {@link RagTraceStore} 供复盘。</li>
 * </ol>
 * 兼容性：5 参构造器把规划/校验/图谱全部接成 disabled 实现，行为与升级前的「关键词+向量」完全一致；
 * <b>生产始终走 10 参构造</b>，5 参构造仅供既有测试与显式降级使用。
 * <p>
 * 多模态：媒体召回是<b>追加</b>而非替换——文本与图谱的 topN 配额不被压缩，
 * 媒体命中跟在后面并携带 {@code mediaKind / fileName / locator} 供溯源；
 * 交给复核器前会剥掉媒体命中的时间码，避免时间码里的数字污染数字校验。
 */
@Slf4j
@Service
public class RagAnswerService {

    /** 语义召回最低相似度：低于此值的向量命中视为噪声，只作为关键词召回的补充 */
    private static final double MIN_SEMANTIC_SCORE = 0.25;

    /** 媒体召回最低相似度：比文本更严，媒体切片没有标题层级，噪声代价更高 */
    private static final double MIN_MEDIA_SEMANTIC_SCORE = 0.30;

    /** 默认召回条数；配置 care.rag.top-n 可覆盖 */
    private static final int DEFAULT_TOP_N = 4;

    /** 上下文总字符上限：再多的资料也会挤占推理并抬高延迟 */
    private static final int MAX_CONTEXT_CHARS = 2400;

    /** 图谱关联块字符上限：只列链路与标题，不把边当结论塞进提示词 */
    private static final int MAX_GRAPH_CONTEXT_CHARS = 400;

    /** 响应里返回的路径上限，避免响应体过大 */
    private static final int MAX_RESPONSE_PATHS = 8;

    /** 答案正文长度上限，超出按句截断，避免模型跑题后溯源失效 */
    private static final int MAX_ANSWER_CHARS = 400;

    private static final String UNKNOWN_ANSWER =
            "知识库未收录这个问题，我也没有找到相关资料，建议你咨询医生或护士。";

    private static final String CHAT_ANSWER =
            "你好，我是居家照护知识助手。你可以问我用药、护理操作或急症处理的问题，"
                    + "比如「漏服了怎么办」「胃管堵了怎么处理」。";

    private final CareKnowledgeService knowledge;
    private final LlmClientService llmClient;
    private final KnowledgeVectorStore vectorStore;
    private final AgentReasoningVerifier verifier;
    private final RagMetrics metrics;
    private final GraphRetriever graphRetriever;
    private final RagQueryPlanner planner;
    private final RagRetrievalValidator validator;
    private final RagTraceStore traceStore;
    /** 多模态向量库；为空时（兼容构造）媒体召回整体关闭，文本链路完全不受影响 */
    private final MediaVectorStore mediaVectorStore;

    @Value("${care.rag.top-n:4}")
    private int topN = DEFAULT_TOP_N;

    /** 生成所用模型配置名，仅用于轨迹/成本归集，不参与推理 */
    @Value("${agent.llm.model:}")
    private String llmModel = "";

    @Value("${care.rag.agentic.max-attempts:2}")
    private int maxAttempts = 2;

    /** 多模态召回总开关；媒体库为空时等价关闭 */
    @Value("${care.multimodal.enabled:true}")
    private boolean mediaEnabled = true;

    /** 媒体召回条数：独立配额，追加在文本 topN 之后，不压缩文本配额 */
    @Value("${care.multimodal.top-n:2}")
    private int mediaTopN = 2;

    /** Multi-Query：把规划器给出的其余检索词各跑一路，RRF 融合（不额外调模型） */
    @Value("${care.rag.multi-query.enabled:true}")
    private boolean multiQueryEnabled = true;

    /** 改写词路权重：低于主路，避免词表扩展词把主路命中挤出 topN */
    @Value("${care.rag.multi-query.weight:0.6}")
    private double multiQueryWeight = 0.6;

    /** 除当前检索词外最多再跑几条改写词 */
    @Value("${care.rag.multi-query.max-queries:3}")
    private int maxMultiQueries = 3;

    /** 意图分类总开关：关闭时 Multi-Query 扩路行为与升级前一致 */
    @Value("${care.rag.query-intent.enabled:true}")
    private boolean queryIntentEnabled = true;

    /** HyDE 触发门槛：主路命中少于该条数才生成假设答案，避免每次问答都多付一次模型调用 */
    @Value("${care.rag.hyde.trigger-hits:2}")
    private int hydeTriggerHits = 2;

    /** 假设答案路权重：它只是检索线索，不能盖过真实召回 */
    @Value("${care.rag.hyde.weight:0.5}")
    private double hydeWeight = 0.5;

    /** 触发模式：low-recall（低召回按需触发，默认）或 hits（旧口径兼容兜底） */
    @Value("${care.rag.hyde.trigger-mode:low-recall}")
    private String hydeTriggerMode = "low-recall";

    /** 灰度比例：按问题哈希稳定取模，0-100；默认 10% 低召回请求才真正触发 */
    @Value("${care.rag.hyde.gray-percent:10}")
    private int hydeGrayPercent = 10;

    /** 语义最低分：低于该分视为低召回，需要 HyDE 补一路 */
    @Value("${care.knowledge.semantic-min:0.35}")
    private double semanticMin = 0.35;

    /** 词表加权关键词通道：与向量路一起进 RRF，默认开启但权重保守 */
    @Value("${care.rag.bm25.enabled:true}")
    private boolean bm25Enabled = true;

    /** 词表加权关键词通道权重：明显低于主路，避免关键词噪声挤掉语义命中 */
    @Value("${care.rag.bm25.weight:0.4}")
    private double bm25Weight = 0.4;

    /** HyDE 生成器；为空时（兼容构造）HyDE 整体关闭 */
    private final RagHydeGenerator hyde;
    /** SAG2 多跳检索通道；为空时（兼容构造）SAG2 通道整体关闭，走既有向量通道 */
    private final Sag2Retrieval sag2Retrieval;
    /** SAG2 事实一致性校验；为空时跳过 SAG2 专项核对，沿用既有 verifier 结论 */
    private final Sag2FactChecker sag2FactChecker;
    /** 语义答案缓存（P1）；为空时（兼容构造）整层关闭，行为与接入前一致 */
    private final RagSemanticCache semanticCache;

    /** SAG2 通道配置：auto（按开关）/ sag2（强制）/ vector（强制既有通道） */
    @Value("${care.sag2.channel:vector}")
    private String sag2Channel = "vector";

    /** SAG2 总开关：channel=auto 时据此决定是否走 SAG2 */
    @Value("${care.sag2.enabled:false}")
    private boolean sag2Enabled = false;

    /**
     * 生产构造器：在既有链路前后接入语义缓存（默认关闭，行为不变）。
     */
    @Autowired
    public RagAnswerService(CareKnowledgeService knowledge, LlmClientService llmClient,
                            KnowledgeVectorStore vectorStore, AgentReasoningVerifier verifier,
                            RagMetrics metrics, GraphRetriever graphRetriever,
                            RagQueryPlanner planner, RagRetrievalValidator validator,
                            RagTraceStore traceStore, MediaVectorStore mediaVectorStore,
                            RagHydeGenerator hyde, Sag2Retrieval sag2Retrieval,
                            Sag2FactChecker sag2FactChecker, RagSemanticCache semanticCache) {
        this.knowledge = knowledge;
        this.llmClient = llmClient;
        this.vectorStore = vectorStore;
        this.verifier = verifier;
        this.metrics = metrics;
        this.graphRetriever = graphRetriever == null ? GraphRetriever.disabled() : graphRetriever;
        this.planner = planner == null ? RagQueryPlanner.disabled() : planner;
        this.validator = validator == null ? RagRetrievalValidator.disabled() : validator;
        this.traceStore = traceStore == null ? RagTraceStore.noop() : traceStore;
        this.mediaVectorStore = mediaVectorStore;
        this.hyde = hyde;
        this.sag2Retrieval = sag2Retrieval;
        this.sag2FactChecker = sag2FactChecker;
        this.semanticCache = semanticCache;
    }

    /**
     * 13 参构造器（既有测试与显式降级使用）：语义缓存关闭，其余行为与 14 参一致。
     */
    public RagAnswerService(CareKnowledgeService knowledge, LlmClientService llmClient,
                            KnowledgeVectorStore vectorStore, AgentReasoningVerifier verifier,
                            RagMetrics metrics, GraphRetriever graphRetriever,
                            RagQueryPlanner planner, RagRetrievalValidator validator,
                            RagTraceStore traceStore, MediaVectorStore mediaVectorStore,
                            RagHydeGenerator hyde, Sag2Retrieval sag2Retrieval,
                            Sag2FactChecker sag2FactChecker) {
        this(knowledge, llmClient, vectorStore, verifier, metrics, graphRetriever, planner,
                validator, traceStore, mediaVectorStore, hyde, sag2Retrieval, sag2FactChecker, null);
    }

    /**
     * 11 参构造器（既有测试与显式降级使用）：SAG2 通道关闭，其余行为与 13 参一致。
     */
    public RagAnswerService(CareKnowledgeService knowledge, LlmClientService llmClient,
                            KnowledgeVectorStore vectorStore, AgentReasoningVerifier verifier,
                            RagMetrics metrics, GraphRetriever graphRetriever,
                            RagQueryPlanner planner, RagRetrievalValidator validator,
                            RagTraceStore traceStore, MediaVectorStore mediaVectorStore,
                            RagHydeGenerator hyde) {
        this(knowledge, llmClient, vectorStore, verifier, metrics, graphRetriever, planner,
                validator, traceStore, mediaVectorStore, hyde, null, null);
    }

    /** 10 参构造器（既有测试与显式降级使用）：HyDE 关闭，其余行为与 11 参一致 */
    public RagAnswerService(CareKnowledgeService knowledge, LlmClientService llmClient,
                            KnowledgeVectorStore vectorStore, AgentReasoningVerifier verifier,
                            RagMetrics metrics, GraphRetriever graphRetriever,
                            RagQueryPlanner planner, RagRetrievalValidator validator,
                            RagTraceStore traceStore, MediaVectorStore mediaVectorStore) {
        this(knowledge, llmClient, vectorStore, verifier, metrics, graphRetriever, planner,
                validator, traceStore, mediaVectorStore, null);
    }

    /**
     * 兼容构造器（仅既有测试与显式降级使用）：规划/校验/图谱全部接成 disabled 实现，
     * 不判跳过、不改写、不引入图谱证据，行为与升级前完全一致。
     */
    public RagAnswerService(CareKnowledgeService knowledge, LlmClientService llmClient,
                            KnowledgeVectorStore vectorStore, AgentReasoningVerifier verifier,
                            RagMetrics metrics) {
        this(knowledge, llmClient, vectorStore, verifier, metrics,
                GraphRetriever.disabled(), RagQueryPlanner.disabled(),
                RagRetrievalValidator.disabled(), RagTraceStore.noop(), null);
    }

    /**
     * 媒体召回构造器（供多模态测试使用）：图谱/规划/校验同样接 disabled，
     * 单独打开媒体向量库，便于验证「文本 topN 不被压缩」与溯源字段。
     */
    public RagAnswerService(CareKnowledgeService knowledge, LlmClientService llmClient,
                            KnowledgeVectorStore vectorStore, AgentReasoningVerifier verifier,
                            RagMetrics metrics, MediaVectorStore mediaVectorStore) {
        this(knowledge, llmClient, vectorStore, verifier, metrics,
                GraphRetriever.disabled(), RagQueryPlanner.disabled(),
                RagRetrievalValidator.disabled(), RagTraceStore.noop(), mediaVectorStore);
    }

    /**
     * 基于知识库作答。
     *
     * @param question 用户原问题
     * @param elderId  提问时关注的老人（可空）
     * @param userId   提问账号（可空），用于检索缺口归因
     */
    public RagAnswer answer(String question, Long elderId, Long userId) {
        return answer(question, elderId, userId, null);
    }

    /**
     * 基于知识库作答（可指定检索通道）。
     *
     * @param channel 可选：{@code auto}（按开关）/ {@code sag2}（强制多跳通道）/
     *                {@code vector}（强制既有向量通道）；为空按配置默认值
     */
    public RagAnswer answer(String question, Long elderId, Long userId, String channel) {
        long start = System.currentTimeMillis();
        String query = question == null ? "" : question.trim();
        String traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 24);
        Sag2Retrieval.Sag2SearchResult sag2Result = null;
        if (query.isEmpty()) {
            long latency = System.currentTimeMillis() - start;
            return new RagAnswer(UNKNOWN_ANSWER, "unknown", false, true, latency, List.of(), 0,
                    List.of(), List.of(), List.of(),
                    retrieval("SKIP", "空问题，跳过检索", "rule", 0, List.of(), null, false, false,
                            traceId, false, 1.0, null));
        }

        // 语义缓存（P1，默认关闭）：命中即跳过检索与生成，latency 记为查缓存耗时
        if (semanticCache != null) {
            Optional<RagAnswer> cached = semanticCache.lookup(query, elderId);
            if (cached.isPresent()) {
                RagAnswer hit = cached.get();
                metrics.record(hit.grounded(), !hit.citations().isEmpty(),
                        sourced(hit.citations()), hit.fromLlm(), hit.latencyMs());
                return hit;
            }
        }

        RagQueryPlanner.Plan plan = plan(query);
        if (!plan.retrieve()) {
            long latency = System.currentTimeMillis() - start;
            // 寒暄/致谢不检索、不调生成模型：省一次调用，也避免把闲聊写进知识库缺口
            metrics.record(true, false, false, latency);
            metrics.recordRetrieval("SKIP", 0, false, 0, 0);
            traceStore.record(new RagTraceStore.Trace(traceId, "knowledge_ask", userId, elderId,
                    query, RagQueryPlanner.normalize(query), "SKIP", plan.reason(), plan.source(), 0,
                    plan.queries(), List.of(), List.of(), Map.of(), latency, List.of(),
                    "", "", false, 1.0));
            return new RagAnswer(CHAT_ANSWER, "chat", false, true, latency, List.of(), 0,
                    List.of(), List.of(), List.of(),
                    retrieval("SKIP", plan.reason(), plan.source(), 0, plan.queries(), null, false,
                            false, traceId, false, 1.0, null));
        }

        boolean sag2Active = useSag2(channel);
        SearchOutcome outcome = sag2Active
                ? searchLoopSag2(query, plan)
                : searchLoop(query, plan, elderId, userId);
        sag2Result = outcome.sag2();
        RagRetrievalValidator.Verdict verdict = outcome.verdict();
        boolean insufficient = outcome.hits().isEmpty()
                || (verdict != null && verdict.action() == RagRetrievalValidator.Action.INSUFFICIENT);
        String decision = insufficient ? "INSUFFICIENT"
                : (outcome.duplicateAvoided() || outcome.attempts() > 1 ? "REWRITE" : "RETRIEVE");
        if (insufficient) {
            long latency = System.currentTimeMillis() - start;
            // 没有命中就不调用生成模型：承认未收录是唯一不会幻觉的答法
            metrics.record(true, false, false, latency);
            metrics.recordRetrieval(decision, outcome.attempts(),
                    !outcome.graph().empty(), outcome.graph().paths().size(),
                    completePaths(outcome.graph()));
            traceStore.record(new RagTraceStore.Trace(traceId, "knowledge_ask", userId, elderId,
                    query, RagQueryPlanner.normalize(query), decision,
                    verdict == null ? "无检索结果" : issues(verdict), plan.source(),
                    outcome.attempts(), outcome.queries(), outcome.graph().seedNames(),
                    List.of(), validation(verdict), latency, hitDetails(outcome.hits()),
                    verdict == null ? "" : verdict.decisionReason(),
                    verdict == null ? "" : verdict.reasonCode(),
                    true, verdict == null ? 1.0 : verdict.coverage()));
            return new RagAnswer(UNKNOWN_ANSWER, "unknown", false, true, latency, List.of(), 0,
                    List.of(), List.of(), List.of(),
                    retrieval(decision, verdict == null ? "无检索结果" : issues(verdict), plan.source(),
                            outcome.attempts(), outcome.queries(), verdict,
                            !outcome.graph().empty(), outcome.duplicateAvoided(), traceId,
                            true, verdict == null ? 1.0 : verdict.coverage(), sag2Result));
        }

        List<Map<String, Object>> hits = outcome.hits();
        GraphRetriever.Result graph = outcome.graph();
        String tier = outcome.precise() ? "precise" : "related";
        List<Map<String, Object>> citations = citations(hits);

        String draft;
        boolean fromLlm = false;
        boolean grounded;
        AgentReasoningVerifier.Verdict reviewed = null;
        LlmClientService.ChatResult generated = null;
        if (llmClient.isAvailable()) {
            try {
                generated = generate(query, hits, graph);
                draft = clamp(generated.content() == null ? "" : generated.content().trim());
                if (draft.isBlank()) {
                    // 模型返回空内容时不能把空答案交给用户，退回资料原文
                    throw new IllegalStateException("大模型返回空内容");
                }
                // 媒体命中的时间码与资产 ID 不进复核证据：时间码里的数字会让数字校验变宽松
                reviewed = verifier.verify(question, verificationHits(hits), draft, null, null);
                if (reviewed != null && reviewed.revised() != null && !reviewed.revised().isBlank()) {
                    // 复核器只在「不新增数据」的前提下改写，采纳后仍带原溯源
                    draft = clamp(reviewed.revised().trim());
                }
                grounded = reviewed == null || reviewed.passed()
                        || (reviewed.revised() != null && !reviewed.revised().isBlank());
                fromLlm = true;
            } catch (Exception e) {
                log.warn("RAG 大模型生成失败，退回知识库模板：{}", e.getMessage());
                draft = templateAnswer(hits);
                grounded = true;
            }
        } else {
            draft = templateAnswer(hits);
            grounded = true;
        }

        // SAG2 专项事实核对：多跳通道额外校验数字与证据一致性，不通过就丢掉生成稿
        if (sag2Result != null && sag2FactChecker != null) {
            Sag2FactChecker.FactReport fact =
                    sag2FactChecker.report(question, sag2Result.evidences(), draft, reviewed);
            if (!fact.grounded()) {
                log.warn("SAG2 事实核对未通过，丢弃生成稿改用资料模板：issues={}", fact.issues());
                draft = templateAnswer(hits);
                grounded = true;
                fromLlm = false;
            }
        }

        String answer = appendCitations(draft, citations);
        long latency = System.currentTimeMillis() - start;
        boolean sourced = sourced(citations);
        metrics.record(grounded, !citations.isEmpty(), sourced, fromLlm, latency);
        metrics.recordRetrieval(decision, outcome.attempts(), !graph.empty(),
                graph.paths().size(), completePaths(graph));
        int promptTokens = generated == null ? 0 : generated.promptTokens();
        int completionTokens = generated == null ? 0 : generated.completionTokens();
        long genLatencyMs = generated == null ? 0 : generated.latencyMs();
        double costUnits = generated == null ? 0
                : llmClient.estimatedCostOf(promptTokens, completionTokens);
        metrics.recordUsage(promptTokens, completionTokens, costUnits);
        traceStore.record(new RagTraceStore.Trace(traceId, "knowledge_ask", userId, elderId,
                query, RagQueryPlanner.normalize(query), decision,
                verdict == null ? "检索结果通过校验" : issues(verdict), plan.source(),
                outcome.attempts(), outcome.queries(), graph.seedNames(), List.copyOf(titles(hits)),
                validation(verdict), latency, hitDetails(hits),
                verdict == null ? "" : verdict.decisionReason(),
                verdict == null ? "" : verdict.reasonCode(),
                false, verdict == null ? 1.0 : verdict.coverage())
                .withUsage(promptTokens, completionTokens, llmModel, genLatencyMs, costUnits));
        RagAnswer response = new RagAnswer(answer, tier, fromLlm, grounded, latency, citations,
                hits.size(), entities(hits, graph), relations(graph), paths(graph),
                retrieval(decision, verdict == null ? "" : issues(verdict), plan.source(),
                        outcome.attempts(), outcome.queries(), verdict, !graph.empty(),
                        outcome.duplicateAvoided(), traceId,
                        false, verdict == null ? 1.0 : verdict.coverage(), sag2Result));
        // 只缓存可溯源答案：拒答/寒暄与无 chunkKey 的答案由缓存层自行判定并丢弃
        if (semanticCache != null) {
            semanticCache.store(query, elderId, response);
        }
        return response;
    }

    /** 引用里是否存在可回溯到 chunkKey 的溯源标注 */
    private static boolean sourced(List<Map<String, Object>> citations) {
        return citations.stream().anyMatch(item -> !text(item.get("chunkKey")).isEmpty());
    }

    /**
     * SAG2 通道检索：一次 {@link Sag2Retrieval} 调用内部完成多跳，返回带 {@code sag2} 标记的命中。
     * <p>检索器为空（兼容构造）时返回空结果，由调用方按「无命中」处理。</p>
     */
    private SearchOutcome searchLoopSag2(String query, RagQueryPlanner.Plan plan) {
        if (sag2Retrieval == null) {
            return new SearchOutcome(List.of(), GraphRetriever.Result.EMPTY, null, 0,
                    List.of(), false, false, null);
        }
        Sag2Retrieval.Sag2SearchResult result = sag2Retrieval.retrieve(query, plan);
        List<Map<String, Object>> hits = sag2Hits(result.evidences());
        RagRetrievalValidator.Verdict verdict = evaluate(query, hits, GraphRetriever.Result.EMPTY, plan);
        return new SearchOutcome(hits, GraphRetriever.Result.EMPTY, verdict, 0,
                List.of(), false, false, result);
    }

    /** 通道选择：显式参数优先，缺省按 {@code care.sag2.channel}；auto 再看总开关 */
    private boolean useSag2(String channel) {
        String effective = (channel == null || channel.isBlank()) ? sag2Channel : channel;
        return switch (effective.toLowerCase()) {
            case "sag2" -> true;
            case "auto" -> sag2Enabled;
            default -> false;
        };
    }

    /** 把 SAG2 证据映射回 {@link KnowledgeChunk} 命中，保持与向量通道同构的字段 */
    private List<Map<String, Object>> sag2Hits(List<Sag2Retrieval.Sag2Evidence> evidences) {
        Map<String, KnowledgeChunk> byKey = new LinkedHashMap<>();
        for (KnowledgeChunk chunk : knowledge.library()) {
            byKey.put(chunk.key(), chunk);
        }
        List<Map<String, Object>> hits = new ArrayList<>();
        for (Sag2Retrieval.Sag2Evidence evidence : evidences) {
            KnowledgeChunk chunk = byKey.get(evidence.hit().sourceId());
            if (chunk == null) {
                continue;
            }
            Map<String, Object> mapped = hit(chunk, evidence.score());
            mapped.put("sag2", true);
            mapped.put("sag2Round", evidence.round());
            hits.add(mapped);
        }
        return hits;
    }

    /** SAG2 检索摘要：写入响应 retrieval，供灰度期对比通道表现 */
    private Map<String, Object> sag2Summary(Sag2Retrieval.Sag2SearchResult sag2) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("rounds", sag2.rounds());
        summary.put("jevDegraded", sag2.jevDegraded());
        summary.put("expandedKeywords", sag2.expandedKeywords());
        summary.put("evidenceCount", sag2.evidences().size());
        summary.put("chunkCount", sag2.chunkCount());
        summary.put("scale", sag2.scale());
        summary.put("latencyMs", sag2.latencyMs());
        return summary;
    }

    /** 规划失败不能拖垮问答：异常时回退为「检索原问题」 */
    private RagQueryPlanner.Plan plan(String query) {
        try {
            RagQueryPlanner.Plan plan = planner.plan(query);
            return plan == null ? RagQueryPlanner.disabled().plan(query) : plan;
        } catch (Exception e) {
            log.warn("检索规划失败，回退为检索原问题：{}", e.getMessage());
            return RagQueryPlanner.disabled().plan(query);
        }
    }

    /**
     * 检索循环：第 1 次沿用既有「向量优先 + 关键词补齐」，图谱作为补充；
     * 校验要求改写且仍有次数时，用改写词重试一次；改写词相同或命中集合未变则停止，避免无效重复。
     */
    private SearchOutcome searchLoop(String query, RagQueryPlanner.Plan plan, Long elderId, Long userId) {
        List<String> queries = new ArrayList<>(
                plan.queries().isEmpty() ? List.of(query) : plan.queries());
        String activeQuery = queries.get(0);
        int attemptsLimit = Math.max(1, maxAttempts);
        List<Map<String, Object>> hits = List.of();
        GraphRetriever.Result graph = GraphRetriever.Result.EMPTY;
        RagRetrievalValidator.Verdict verdict = null;
        boolean duplicateAvoided = false;
        boolean precise = false;
        Set<String> previousTitles = new LinkedHashSet<>();
        int attempts = 0;

        while (attempts < attemptsLimit) {
            attempts++;
            // 一次向量化：原话给向量库、归一化文本给关键词打分的语义项；同一条问题只付一次嵌入往返
            CareKnowledgeService.QueryVectors vectors = knowledge.embedQuery(activeQuery);
            List<Map<String, Object>> keywordHits = safeList(knowledge.search(activeQuery, topN + 4, "rag",
                    elderId, userId, vectors == null ? null : vectors.normalized(), true));
            precise = !keywordHits.isEmpty() && Boolean.TRUE.equals(keywordHits.get(0).get("exact"));
            hits = hybridRetrieve(activeQuery, keywordHits, vectors == null ? null : vectors.raw());
            // Multi-Query：规划器给出的其余检索词各跑一路，按 RRF 融合（扩展路不写缺口日志）
            hits = multiQuery(hits, plan, activeQuery, elderId, userId);
            // HyDE：主路命中不足时用假设答案补一路语义召回（默认关闭）
            hits = hydeSupplement(hits, activeQuery);
            graph = graphSearch(activeQuery, userId);
            hits = fuse(hits, graph, precise);
            // 媒体召回追加在文本与图谱之后：文本 topN 配额不被压缩
            hits = appendMedia(hits, vectors == null ? null : vectors.raw());
            if (hits.isEmpty()) {
                // 无命中检索计入无效检索率：把「白跑一次」显式暴露出来
                metrics.recordInvalidAttempt();
            }
            verdict = evaluate(query, hits, graph, plan);
            if (verdict == null || verdict.action() == RagRetrievalValidator.Action.ACCEPT) {
                break;
            }
            if (verdict.action() == RagRetrievalValidator.Action.REWRITE) {
                String rewritten = verdict.rewrittenQuery();
                Set<String> titles = titles(hits);
                boolean duplicate = rewritten.isBlank()
                        || RagQueryPlanner.normalize(rewritten).equals(RagQueryPlanner.normalize(activeQuery))
                        || (!previousTitles.isEmpty() && titles.equals(previousTitles));
                if (duplicate) {
                    // 先判重复再判次数：即使已经用完重试次数，「改写词没变」也要计一次无效检索
                    duplicateAvoided = true;
                    metrics.recordInvalidAttempt();
                    break;
                }
                if (attempts < attemptsLimit) {
                    previousTitles.clear();
                    previousTitles.addAll(titles);
                    activeQuery = rewritten;
                    if (!queries.contains(rewritten)) {
                        queries.add(rewritten);
                    }
                    continue;
                }
            }
            break;
        }
        return new SearchOutcome(hits, graph, verdict, attempts, List.copyOf(queries),
                duplicateAvoided, precise, null);
    }

    private RagRetrievalValidator.Verdict evaluate(String question, List<Map<String, Object>> hits,
                                                   GraphRetriever.Result graph, RagQueryPlanner.Plan plan) {
        try {
            return validator.evaluate(question, hits, graph, plan);
        } catch (Exception e) {
            log.warn("召回校验失败，按采纳处理：{}", e.getMessage());
            return new RagRetrievalValidator.Verdict(RagRetrievalValidator.Action.ACCEPT,
                    new RagRetrievalValidator.Metrics(1, 1, 1), List.of(), "", "fallback");
        }
    }

    /**
     * 实时召回：优先用向量库的语义 Top N，不足部分用关键词检索补齐。
     * <p>
     * 向量库不可用（未配置嵌入模型或尚未建索引）时整体退化为关键词检索，功能不中断。
     *
     * @param queryVector 原话的查询向量（由 {@link CareKnowledgeService#embedQuery} 一次算好）；
     *                    {@code null} 表示嵌入不可用，本次不做向量召回
     */
    private List<Map<String, Object>> retrieve(String query, List<Map<String, Object>> keywordHits,
                                               double[] queryVector) {
        return merge(vectorHits(queryVector), keywordHits);
    }

    /**
     * 词表加权混合召回：向量路（语义）与词表加权关键词路（bm25）各算一路进 RRF。
     * <p>
     * 只在两路都有命中时才融合；单路命中沿用原来的「向量优先 + 关键词补齐」，
     * 避免关键词噪声挤掉语义命中，也保证向量不可用时行为完全不变。
     */
    private List<Map<String, Object>> hybridRetrieve(String query, List<Map<String, Object>> keywordHits,
                                                     double[] queryVector) {
        List<Map<String, Object>> vector = vectorHits(queryVector);
        List<Map<String, Object>> keyword = new ArrayList<>();
        for (Map<String, Object> hit : safeList(keywordHits)) {
            if (keyword.size() >= topN) {
                break;
            }
            keyword.add(hit);
        }
        if (!bm25Enabled || vector.isEmpty() || keyword.isEmpty()) {
            return merge(vector, keywordHits);
        }
        return RagFusion.fuse(List.of(
                new RagFusion.Route(RagFusion.ROUTE_PRIMARY, 1.0, vector),
                new RagFusion.Route(RagFusion.ROUTE_BM25, bm25Weight, keyword)), topN);
    }

    /** 向量优先 + 关键词补齐，按标题去重并截断到 topN */
    private List<Map<String, Object>> merge(List<Map<String, Object>> vectorHits,
                                            List<Map<String, Object>> keywordHits) {
        List<Map<String, Object>> merged = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Map<String, Object> hit : vectorHits) {
            if (seen.add(text(hit.get("title")))) {
                merged.add(hit);
            }
        }
        for (Map<String, Object> hit : keywordHits) {
            if (merged.size() >= topN) {
                break;
            }
            if (seen.add(text(hit.get("title")))) {
                merged.add(hit);
            }
        }
        return merged;
    }

    /**
     * 纯向量召回：按语义相似度取前 topN，低于阈值视为噪声。
     * <p>
     * 向量库不可用（未配置嵌入模型、尚未建索引、查询向量缺失或调用异常）时返回空，
     * 调用方自动退化为关键词召回，功能不中断。
     */
    private List<Map<String, Object>> vectorHits(double[] queryVector) {
        if (queryVector == null || queryVector.length == 0) {
            return List.of();
        }
        try {
            if (!vectorStore.ready()) {
                return List.of();
            }
            List<Map<String, Object>> hits = new ArrayList<>();
            for (KnowledgeVectorStore.RetrievedChunk retrieved : vectorStore.searchDetailed(queryVector, topN)) {
                if (retrieved.score() < MIN_SEMANTIC_SCORE) {
                    continue;
                }
                Map<String, Object> hit = hit(retrieved.chunk(), retrieved.score());
                // 归因：这条是靠标题、正文还是常见问法召回的，写进轨迹供父子索引调参
                hit.put("matchedField", retrieved.field());
                hit.put("matchedChild", retrieved.child().key());
                hits.add(hit);
            }
            return hits;
        } catch (Exception e) {
            // 向量库不可用（连接中断/索引损坏）时不能拖垮问答，降级为关键词召回
            log.warn("向量检索不可用，本次降级为关键词召回：{}", e.getMessage());
            return List.of();
        }
    }

    /**
     * Multi-Query：把规划器给出的其余检索词各跑一路，用 RRF 与主路融合。
     * <p>
     * 规划器本来就在生成改写词（词表扩展或模型改写），不用白不用；扩展路权重低于主路，
     * 且<b>不写检索缺口日志</b>——否则一次问答会把同一个缺口重复记好几遍。
     * 多条扩展词共用一次批量嵌入，代价只是一次往返。
     */
    private List<Map<String, Object>> multiQuery(List<Map<String, Object>> primary,
                                                 RagQueryPlanner.Plan plan, String activeQuery,
                                                 Long elderId, Long userId) {
        if (!multiQueryEnabled || plan == null || plan.queries().size() < 2) {
            return primary;
        }
        int expansionLimit = expansionLimit(plan);
        if (expansionLimit <= 0) {
            // 单一事实型：扩路只会引入噪声，保持主路结果
            return primary;
        }
        List<String> expansions = new ArrayList<>();
        for (String candidate : plan.queries()) {
            String clean = candidate == null ? "" : candidate.trim();
            if (clean.isEmpty() || expansions.contains(clean)
                    || RagQueryPlanner.normalize(clean).equals(RagQueryPlanner.normalize(activeQuery))) {
                continue;
            }
            expansions.add(clean);
            if (expansions.size() >= expansionLimit) {
                break;
            }
        }
        if (expansions.isEmpty()) {
            return primary;
        }
        List<CareKnowledgeService.QueryVectors> vectors = knowledge.embedQueries(expansions);
        List<RagFusion.Route> routes = new ArrayList<>();
        routes.add(new RagFusion.Route("primary", 1.0, primary));
        for (int i = 0; i < expansions.size(); i++) {
            String expansion = expansions.get(i);
            CareKnowledgeService.QueryVectors vector = vectors == null || i >= vectors.size()
                    ? null : vectors.get(i);
            List<Map<String, Object>> keywordHits = safeList(knowledge.search(expansion, topN + 4, "rag",
                    elderId, userId, vector == null ? null : vector.normalized(), false));
            routes.add(new RagFusion.Route(expansion, multiQueryWeight,
                    retrieve(expansion, keywordHits, vector == null ? null : vector.raw())));
        }
        metrics.recordExpansion(false);
        return RagFusion.fuse(routes, topN);
    }

    /**
     * 本次允许的扩路数量：单一事实型不扩路，其余意图扩到 {@code maxMultiQueries}。
     * 意图开关关闭时退回升级前的行为（一律允许扩路）。
     */
    private int expansionLimit(RagQueryPlanner.Plan plan) {
        if (!queryIntentEnabled || plan == null) {
            return Math.max(1, maxMultiQueries);
        }
        return plan.intent() == RagQueryPlanner.Intent.SINGLE_FACT
                ? 0 : Math.max(1, maxMultiQueries);
    }

    /**
     * HyDE：主路低召回时，让模型写一段假设答案，再用它的向量补一路纯语义召回。
     * <p>
     * 假设答案<b>只做检索线索</b>，不进提示词、不进答复，因此不会把模型编的内容带给用户；
     * 默认开启（{@code care.rag.hyde.enabled=true}），但只对低召回问题按灰度比例触发，
     * 避免对已经答得好的请求多付一次模型调用。
     */
    private List<Map<String, Object>> hydeSupplement(List<Map<String, Object>> hits, String query) {
        if (hyde == null || !hyde.enabled() || !shouldTriggerHyde(hits, query)) {
            return hits;
        }
        String hypothetical = hyde.hypothetical(query);
        if (hypothetical == null || hypothetical.isBlank()) {
            return hits;
        }
        CareKnowledgeService.QueryVectors vectors = knowledge.embedQuery(hypothetical);
        if (vectors == null) {
            return hits;
        }
        List<Map<String, Object>> supplement = vectorHits(vectors.raw());
        if (supplement.isEmpty()) {
            return hits;
        }
        metrics.recordExpansion(true);
        return RagFusion.fuse(List.of(new RagFusion.Route("primary", 1.0, hits),
                new RagFusion.Route("hyde", hydeWeight, supplement)), topN);
    }

    /**
     * 是否需要 HyDE 兜底：
     * <ul>
     *   <li>{@code low-recall}（默认）：命中数不足 topN，或最高语义分低于 {@code care.knowledge.semantic-min}；</li>
     *   <li>{@code hits}：旧口径兼容，命中数达到 {@code trigger-hits} 才触发。</li>
     * </ul>
     * 命中不足还要过灰度比例，保证放量可控、可回滚。
     */
    private boolean shouldTriggerHyde(List<Map<String, Object>> hits, String query) {
        List<Map<String, Object>> safeHits = safeList(hits);
        boolean lowRecall;
        if ("hits".equalsIgnoreCase(hydeTriggerMode)) {
            lowRecall = safeHits.size() >= Math.max(1, hydeTriggerHits);
        } else {
            double best = 0;
            for (Map<String, Object> hit : safeHits) {
                best = Math.max(best, semanticScore(hit));
            }
            lowRecall = safeHits.size() < topN || best < semanticMin;
        }
        if (!lowRecall) {
            return false;
        }
        return grayAllowed(query);
    }

    /** 灰度：按问题文本哈希稳定取模，同一问题每次判定一致 */
    private boolean grayAllowed(String query) {
        int percent = Math.max(0, Math.min(100, hydeGrayPercent));
        if (percent >= 100) {
            return true;
        }
        if (percent <= 0) {
            return false;
        }
        String key = query == null ? "" : query;
        return Math.floorMod(key.hashCode(), 100) < percent;
    }

    private static double semanticScore(Map<String, Object> hit) {
        double value = number(hit.get("semantic"));
        return value > 1 ? value / 100.0 : value;
    }

    private static double number(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return 0;
    }

    private static List<Map<String, Object>> safeList(List<Map<String, Object>> hits) {
        return hits == null ? List.of() : hits;
    }

    private GraphRetriever.Result graphSearch(String query, Long userId) {
        try {
            // G5：生产入口带 userId 分桶，未命中灰度时返回空结果，问答退回向量+关键词
            GraphRetriever.Result result = graphRetriever.search(query, topN, userId);
            return result == null ? GraphRetriever.Result.EMPTY : result;
        } catch (Exception e) {
            log.warn("图谱检索失败，本次只用关键词+向量：{}", e.getMessage());
            return GraphRetriever.Result.EMPTY;
        }
    }

    /**
     * 融合图谱命中：已在列表中的条目只附加实体与路径；图谱独有条目按多概念强度插入，
     * 多概念（≥2 个种子同时到达）且无精确命中时置顶，否则插到第 2 位，最终仍按 topN 截断。
     */
    private List<Map<String, Object>> fuse(List<Map<String, Object>> hits,
                                           GraphRetriever.Result graph, boolean precise) {
        if (graph == null || graph.empty()) {
            return hits;
        }
        List<Map<String, Object>> merged = new ArrayList<>(hits);
        Map<String, Integer> indexByTitle = new LinkedHashMap<>();
        for (int i = 0; i < merged.size(); i++) {
            indexByTitle.put(text(merged.get(i).get("title")), i);
        }
        for (GraphRetriever.ScoredChunk scored : graph.chunks()) {
            String title = scored.chunk().title();
            Integer existing = indexByTitle.get(title);
            if (existing != null) {
                attachGraph(merged.get(existing), scored);
                continue;
            }
            if (merged.size() >= topN && scored.seedCount() < 2) {
                continue;
            }
            Map<String, Object> row = hit(scored.chunk());
            row.put("fromGraph", Boolean.TRUE);
            attachGraph(row, scored);
            int position = scored.seedCount() >= 2 && !precise ? 0 : Math.min(1, merged.size());
            if (merged.size() >= topN) {
                merged.remove(merged.size() - 1);
            }
            merged.add(position, row);
            indexByTitle.clear();
            for (int i = 0; i < merged.size(); i++) {
                indexByTitle.put(text(merged.get(i).get("title")), i);
            }
        }
        return merged.size() > topN ? new ArrayList<>(merged.subList(0, topN)) : merged;
    }

    private void attachGraph(Map<String, Object> hit, GraphRetriever.ScoredChunk scored) {
        @SuppressWarnings("unchecked")
        Set<String> entities = hit.get("entities") instanceof Set<?> existing
                ? new LinkedHashSet<>((Set<String>) existing) : new LinkedHashSet<>();
        entities.addAll(scored.matchedEntities());
        hit.put("entities", new ArrayList<>(entities));
        hit.put("paths", pathMaps(scored.paths()));
        hit.put("graphScore", scored.score());
        hit.put("graphSeedCount", scored.seedCount());
        for (GraphRetriever.Path path : scored.paths()) {
            for (GraphRetriever.Step step : path.steps()) {
                if (step.evidence() != null && !step.evidence().snippet().isEmpty()) {
                    hit.putIfAbsent("snippet", step.evidence().snippet());
                    hit.putIfAbsent("chunkKey", step.evidence().chunkKey());
                    return;
                }
            }
        }
    }

    /** 结构化拼接：编号切片 + 来源/复核日期随正文一起进提示词；图谱关联只列链路标题 */
    private LlmClientService.ChatResult generate(String question, List<Map<String, Object>> hits,
                                                  GraphRetriever.Result graph) {
        StringBuilder context = new StringBuilder();
        int index = 1;
        for (Map<String, Object> hit : hits) {
            if (context.length() > MAX_CONTEXT_CHARS) {
                break;
            }
            String content = abbreviate(text(hit.get("content")), MAX_CONTEXT_CHARS - context.length());
            context.append('[').append(index++).append("] ")
                    .append(text(hit.get("title"))).append('\n');
            if (Boolean.TRUE.equals(hit.get("fromMedia"))) {
                // 媒体条目没有文献来源，改为标明媒体类型、文件与定位，让模型知道这是素材而非指南
                context.append("媒体类型：").append(text(hit.get("mediaLabel")))
                        .append(" ｜ 文件：").append(text(hit.get("fileName")))
                        .append(" ｜ 定位：").append(text(hit.get("locator"))).append('\n')
                        .append(content).append("\n\n");
                continue;
            }
            context.append("来源：").append(text(hit.get("source")))
                    .append(" / ").append(text(hit.get("issuer")))
                    .append(" ｜ 复核日期：").append(text(hit.get("reviewedAt")))
                    .append(" ｜ 证据等级：").append(text(hit.get("evidenceLevel"))).append('\n')
                    .append(content).append("\n\n");
        }
        String graphBlock = graphContext(graph);
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.<String, Object>of("role", "system", "content", AgentPrompt.ragAnswer()));
        messages.add(Map.<String, Object>of("role", "user",
                "content", "参考资料（仅允许依据以下内容回答）：\n" + context
                        + (graphBlock.isEmpty() ? "" : "\n" + graphBlock + "\n")
                        + "\n用户问题：" + question));
        // 返回完整结果而不只是文本：调用方需要 token 用量与生成耗时做成本/延迟归集
        return llmClient.chat(messages, List.of(), 0.0);
    }

    /** 图谱关联块：只列「种子—关系—条目标题」，不把边本身当结论 */
    private String graphContext(GraphRetriever.Result graph) {
        if (graph == null || graph.empty()) {
            return "";
        }
        StringBuilder block = new StringBuilder("图谱关联（仅用于组织资料，不得据此推断新结论）：\n");
        for (GraphRetriever.ScoredChunk scored : graph.chunks()) {
            if (block.length() > MAX_GRAPH_CONTEXT_CHARS) {
                break;
            }
            block.append("- 《").append(scored.chunk().title()).append("》 ← ")
                    .append(String.join("、", scored.matchedEntities()));
            if (scored.seedCount() >= 2) {
                block.append("（多概念交叉）");
            }
            block.append('\n');
        }
        return abbreviate(block.toString().trim(), MAX_GRAPH_CONTEXT_CHARS);
    }

    /** 模型不可用时的兜底：只转述第一条命中的正文片段，不做任何延伸 */
    private String templateAnswer(List<Map<String, Object>> hits) {
        Map<String, Object> first = hits.get(0);
        String title = text(first.get("title"));
        String content = abbreviate(text(first.get("content")), 120);
        if (Boolean.TRUE.equals(first.get("fromMedia"))) {
            return "媒体素材《" + title + "》提到：" + content
                    + "（以上为素材原文要点，具体用药请遵医嘱）";
        }
        return "知识库条目《" + title + "》提到：" + content
                + "（以上为资料原文要点，具体用药请遵医嘱）";
    }

    /** 结果末尾统一追加参考来源，保证「问什么都能指回哪一条」 */
    private String appendCitations(String answer, List<Map<String, Object>> citations) {
        if (citations.isEmpty()) {
            return answer;
        }
        StringBuilder footer = new StringBuilder("\n\n参考来源：");
        int index = 1;
        for (Map<String, Object> citation : citations) {
            footer.append('\n').append(index++).append(". 《").append(text(citation.get("title"))).append('》');
            if (Boolean.TRUE.equals(citation.get("fromMedia"))) {
                // 媒体条目渲染为「《文件名》（视频 · 00:05 画面）」，与文献来源格式区分
                String label = text(citation.get("mediaLabel"));
                String locator = text(citation.get("locator"));
                footer.append("（").append(label.isEmpty() ? "媒体" : label);
                if (!locator.isEmpty()) {
                    footer.append(" · ").append(locator);
                }
                footer.append("）。");
                continue;
            }
            String source = text(citation.get("source"));
            String issuer = text(citation.get("issuer"));
            if (!source.isEmpty()) {
                footer.append("，").append(source);
            }
            if (!issuer.isEmpty()) {
                footer.append("（").append(issuer).append("）");
            }
            String reviewedAt = text(citation.get("reviewedAt"));
            if (!reviewedAt.isEmpty()) {
                footer.append("，复核日期 ").append(reviewedAt);
            }
            footer.append('。');
        }
        return answer + footer;
    }

    /** 去重后的引用列表，顺序与上下文一致；chunkKey 用于回溯到图谱/向量入库的主键 */
    private List<Map<String, Object>> citations(List<Map<String, Object>> hits) {
        List<Map<String, Object>> result = new ArrayList<>();
        Set<String> titles = new LinkedHashSet<>();
        for (Map<String, Object> hit : hits) {
            if (!titles.add(text(hit.get("title")))) {
                continue;
            }
            Map<String, Object> citation = new LinkedHashMap<>();
            citation.put("title", hit.get("title"));
            citation.put("source", hit.get("source"));
            citation.put("issuer", hit.get("issuer"));
            citation.put("reviewedAt", hit.get("reviewedAt"));
            citation.put("evidenceLevel", hit.get("evidenceLevel"));
            citation.put("stale", Boolean.TRUE.equals(hit.get("stale")));
            citation.put("chunkKey", text(hit.get("chunkKey")).isEmpty()
                    ? text(hit.get("title")) : hit.get("chunkKey"));
            if (!text(hit.get("snippet")).isEmpty()) {
                citation.put("snippet", hit.get("snippet"));
            }
            if (Boolean.TRUE.equals(hit.get("fromMedia"))) {
                // 溯源必须能回答「哪个文件、哪种媒体、哪一段」，所以这三个字段随引用一起输出
                citation.put("fromMedia", Boolean.TRUE);
                citation.put("mediaKind", hit.get("mediaKind"));
                citation.put("mediaLabel", hit.get("mediaLabel"));
                citation.put("assetId", hit.get("assetId"));
                citation.put("fileName", hit.get("fileName"));
                citation.put("locator", hit.get("locator"));
            }
            result.add(citation);
        }
        return result;
    }

    private List<String> entities(List<Map<String, Object>> hits, GraphRetriever.Result graph) {
        Set<String> names = new LinkedHashSet<>();
        if (graph != null) {
            names.addAll(graph.seedNames());
        }
        for (Map<String, Object> hit : hits) {
            if (hit.get("entities") instanceof List<?> list) {
                for (Object item : list) {
                    if (item != null) {
                        names.add(String.valueOf(item));
                    }
                }
            }
        }
        return List.copyOf(names);
    }

    private List<Map<String, Object>> relations(GraphRetriever.Result graph) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (graph == null || graph.empty()) {
            return result;
        }
        for (GraphRetriever.Relation relation : graph.relations()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("from", relation.from());
            row.put("relation", relation.relation());
            row.put("to", relation.to());
            row.put("weight", relation.weight());
            row.put("chunkKey", relation.evidence().chunkKey());
            row.put("snippet", relation.evidence().snippet());
            result.add(row);
        }
        return result;
    }

    private List<Map<String, Object>> paths(GraphRetriever.Result graph) {
        if (graph == null || graph.empty()) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (GraphRetriever.Path path : graph.paths()) {
            if (result.size() >= MAX_RESPONSE_PATHS) {
                break;
            }
            result.add(pathMap(path));
        }
        return result;
    }

    private List<Map<String, Object>> pathMaps(List<GraphRetriever.Path> paths) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (GraphRetriever.Path path : paths) {
            result.add(pathMap(path));
        }
        return result;
    }

    private Map<String, Object> pathMap(GraphRetriever.Path path) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("seeds", path.seeds());
        row.put("score", path.score());
        row.put("complete", path.complete());
        List<Map<String, Object>> steps = new ArrayList<>();
        for (GraphRetriever.Step step : path.steps()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("from", step.from());
            item.put("relation", step.relation());
            item.put("to", step.to());
            if (step.evidence() != null) {
                item.put("chunkKey", step.evidence().chunkKey());
                item.put("chunkTitle", step.evidence().chunkTitle());
                item.put("snippet", step.evidence().snippet());
            }
            steps.add(item);
        }
        row.put("steps", steps);
        return row;
    }

    private Map<String, Object> retrieval(String decision, String reason, String source, int attempts,
                                          List<String> queries, RagRetrievalValidator.Verdict verdict,
                                          boolean graphUsed, boolean duplicateAvoided, String traceId,
                                          boolean refused, double coverage,
                                          Sag2Retrieval.Sag2SearchResult sag2) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("decision", decision);
        data.put("reason", reason == null ? "" : reason);
        data.put("source", source == null ? "rule" : source);
        data.put("attempts", attempts);
        data.put("queries", queries == null ? List.of() : queries);
        if (verdict != null) {
            Map<String, Object> validation = new LinkedHashMap<>();
            validation.put("action", verdict.action().name());
            validation.put("relevance", verdict.metrics().relevance());
            validation.put("completeness", verdict.metrics().completeness());
            validation.put("usability", verdict.metrics().usability());
            data.put("validation", validation);
        }
        data.put("graphUsed", graphUsed);
        data.put("duplicateAvoided", duplicateAvoided);
        data.put("traceId", traceId);
        data.put("refused", refused);
        data.put("coverage", coverage);
        data.put("channel", sag2 != null ? "sag2" : "vector");
        if (sag2 != null) {
            data.put("sag2", sag2Summary(sag2));
        }
        return data;
    }

    private Map<String, Object> validation(RagRetrievalValidator.Verdict verdict) {
        if (verdict == null) {
            return Map.of();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("action", verdict.action().name());
        data.put("relevance", verdict.metrics().relevance());
        data.put("completeness", verdict.metrics().completeness());
        data.put("usability", verdict.metrics().usability());
        data.put("coverage", verdict.coverage());
        data.put("source", verdict.source());
        data.put("issues", verdict.issues());
        data.put("decisionReason", verdict.decisionReason());
        data.put("reasonCode", verdict.reasonCode());
        return data;
    }

    private static String issues(RagRetrievalValidator.Verdict verdict) {
        return verdict.issues().isEmpty() ? "" : String.join("；", verdict.issues());
    }

    private static int completePaths(GraphRetriever.Result graph) {
        if (graph == null) {
            return 0;
        }
        return (int) graph.paths().stream().filter(GraphRetriever.Path::complete).count();
    }

    private static Set<String> titles(List<Map<String, Object>> hits) {
        Set<String> titles = new LinkedHashSet<>();
        for (Map<String, Object> hit : hits) {
            titles.add(text(hit.get("title")));
        }
        return titles;
    }

    private Map<String, Object> hit(KnowledgeChunk chunk, double score) {
        Map<String, Object> hit = hit(chunk);
        hit.put("score", Math.round(score * 100) / 100.0);
        hit.put("semantic", Math.round(score * 100) / 100.0);
        hit.put("fromVector", Boolean.TRUE);
        return hit;
    }

    /**
     * 命中明细：每条命中的召回路径与子块字段，随检索轨迹落库供归因。
     * <p>
     * 单路检索时 {@code routes} 缺省为 primary；向量命中才带 {@code matchedField}
     * （title / body / question），关键词命中没有子块字段概念，留空即可。
     */
    private static List<Map<String, Object>> hitDetails(List<Map<String, Object>> hits) {
        List<Map<String, Object>> details = new ArrayList<>();
        for (Map<String, Object> hit : hits) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("title", text(hit.get("title")));
            item.put("routes", hit.get("routes") instanceof List<?> routes ? routes : List.of("primary"));
            item.put("field", text(hit.get("matchedField")));
            item.put("score", hit.get("fusedScore") == null ? hit.get("score") : hit.get("fusedScore"));
            details.add(item);
        }
        return details;
    }

    private Map<String, Object> hit(KnowledgeChunk chunk) {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", chunk.title());
        hit.put("content", chunk.content());
        hit.put("score", 0.0);
        hit.put("semantic", 0.0);
        hit.put("category", chunk.category());
        hit.put("source", chunk.source());
        hit.put("issuer", chunk.issuer());
        hit.put("reviewedAt", chunk.reviewedAt());
        hit.put("evidenceLevel", chunk.evidenceLevel());
        hit.put("tags", chunk.tagsOrEmpty());
        hit.put("stale", Boolean.FALSE);
        hit.put("exact", Boolean.FALSE);
        hit.put("chunkKey", chunk.key());
        return hit;
    }

    /**
     * 追加多模态召回：媒体命中<b>加在</b>文本与图谱命中之后，不占用文本 topN 配额。
     * <p>
     * 任何一步不可用（开关关闭、未注入、库空、无查询向量）都直接返回原列表，
     * 文本问答行为与升级前逐字一致。查询向量复用检索循环里已经算好的那一份，
     * 媒体召回不额外付一次嵌入往返。
     */
    private List<Map<String, Object>> appendMedia(List<Map<String, Object>> hits, double[] queryVector) {
        if (!mediaEnabled || mediaVectorStore == null || queryVector == null || queryVector.length == 0) {
            return hits;
        }
        try {
            if (!mediaVectorStore.ready()) {
                return hits;
            }
            List<Map<String, Object>> merged = new ArrayList<>(hits);
            for (MediaVectorStore.ScoredMediaChunk scored : mediaVectorStore.search(queryVector, mediaTopN)) {
                if (scored.score() < MIN_MEDIA_SEMANTIC_SCORE) {
                    continue;
                }
                merged.add(mediaHit(scored));
            }
            return merged;
        } catch (Exception e) {
            // 媒体库不可用（连接中断/索引损坏）时不能拖垮问答，本次只用文本召回
            log.warn("多模态检索不可用，本次仅用文本召回：{}", e.getMessage());
            return hits;
        }
    }

    /** 媒体命中：与文本 hit 同构，额外携带媒体类型、文件、资产与定位 */
    private Map<String, Object> mediaHit(MediaVectorStore.ScoredMediaChunk scored) {
        MediaChunk chunk = scored.chunk();
        MediaKind kind = chunk.kind();
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", chunk.fileName());
        hit.put("content", chunk.content());
        hit.put("score", Math.round(scored.score() * 100) / 100.0);
        hit.put("semantic", Math.round(scored.score() * 100) / 100.0);
        hit.put("category", kind == null ? "媒体素材" : kind.label());
        hit.put("source", "多模态知识素材");
        hit.put("issuer", "");
        hit.put("reviewedAt", "");
        hit.put("evidenceLevel", "");
        hit.put("tags", List.of());
        hit.put("stale", Boolean.FALSE);
        hit.put("exact", Boolean.FALSE);
        hit.put("chunkKey", chunk.key());
        hit.put("fromMedia", Boolean.TRUE);
        hit.put("mediaKind", kind == null ? "" : kind.name());
        hit.put("mediaLabel", kind == null ? "媒体" : kind.label());
        hit.put("assetId", chunk.assetId());
        hit.put("fileName", chunk.fileName());
        hit.put("locator", chunk.locator());
        return hit;
    }

    /**
     * 交给复核器的命中列表：媒体条目剥掉 {@code locator} 与 {@code assetId}。
     * <p>
     * {@code GroundingGuard.evidenceOf()} 会把 hit map 的<b>所有 value</b> 拼成证据文本，
     * 时间码里的数字一旦进了证据，数字校验就会变得宽松（「00:05」会被当成可引用的数字）。
     * 文本命中原样不动，只剥媒体。
     */
    private static List<Map<String, Object>> verificationHits(List<Map<String, Object>> hits) {
        List<Map<String, Object>> result = new ArrayList<>(hits.size());
        for (Map<String, Object> hit : hits) {
            if (!Boolean.TRUE.equals(hit.get("fromMedia"))) {
                result.add(hit);
                continue;
            }
            Map<String, Object> copy = new LinkedHashMap<>(hit);
            copy.remove("locator");
            copy.remove("assetId");
            result.add(copy);
        }
        return result;
    }

    private String clamp(String content) {
        if (content.length() <= MAX_ANSWER_CHARS) {
            return content;
        }
        String cut = content.substring(0, MAX_ANSWER_CHARS);
        int lastPunctuation = Math.max(cut.lastIndexOf('。'), cut.lastIndexOf('；'));
        return lastPunctuation > 80 ? cut.substring(0, lastPunctuation + 1) : cut + "…";
    }

    private static String abbreviate(String text, int max) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, Math.max(max, 0)) + "…";
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** 一次问答的检索结果与校验结论 */
    private record SearchOutcome(List<Map<String, Object>> hits, GraphRetriever.Result graph,
                                 RagRetrievalValidator.Verdict verdict, int attempts,
                                 List<String> queries, boolean duplicateAvoided, boolean precise,
                                 Sag2Retrieval.Sag2SearchResult sag2) {
    }

    /** RAG 答复与溯源结果 */
    public record RagAnswer(String answer, String tier, boolean fromLlm, boolean grounded,
                            long latencyMs, List<Map<String, Object>> citations, int chunks,
                            List<String> entities, List<Map<String, Object>> relations,
                            List<Map<String, Object>> paths, Map<String, Object> retrieval) {

        public RagAnswer {
            entities = entities == null ? List.of() : List.copyOf(entities);
            relations = relations == null ? List.of() : List.copyOf(relations);
            paths = paths == null ? List.of() : List.copyOf(paths);
            retrieval = retrieval == null ? Map.of() : retrieval;
        }
    }
}
