package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.DoubleAdder;

/**
 * 知识图谱存储层：启动加载、增量重建、内存只读图对外供给。
 * <p>
 * 与 {@code KnowledgeVectorStore} 同模式：库表为空时异步构建，任何异常都只降级为空图，
 * 不阻断启动与问答；索引元数据记录「文档哈希 + 抽取器版本 + 词表版本」三者，
 * 三者都未变时直接跳过重建，避免每次启动重算约 200 条切片的实体与关系。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeGraphStore {

    static final String META_DOCUMENT_HASH = "graph_document_hash";
    static final String META_EXTRACT_VERSION = "graph_extract_version";
    static final String META_LEXICON_VERSION = "graph_lexicon_version";
    static final String META_BUILT_AT = "graph_built_at";
    /** 建图时的大模型增强开关：开关变化必须触发重建，否则增强打开后永远不生效 */
    static final String META_LLM_EXTRACT = "graph_llm_extract";
    /** 建图时的增强灰度比例：灰度档位变化必须触发重建，否则新档位不生效 */
    static final String META_ENRICH_GRAY_PERCENT = "graph_enrich_gray_percent";

    /** 单批写入边的条数：太大容易顶到 MySQL 包体上限，太小往返次数多 */
    private static final int EDGE_BATCH = 200;

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final CareKnowledgeService careKnowledgeService;
    private final LlmGraphEnricher llmGraphEnricher;

    @Value("${care.rag.graph.enabled:true}")
    private boolean enabled = true;

    @Value("${care.rag.graph.auto-build:true}")
    private boolean autoBuild = true;

    /** 大模型增强抽取开关：与抽取器版本、词表版本一起决定是否需要重建 */
    @Value("${care.rag.graph.llm-extract:false}")
    private boolean llmExtract = false;

    /** 增强灰度比例：0-100，按 chunk_key 稳定哈希分桶；0=不增强，100=全量 */
    @Value("${care.rag.graph.enrich.gray-percent:0}")
    private int enrichGrayPercent = 0;

    private volatile KnowledgeGraph graph = KnowledgeGraph.EMPTY;
    /** 上次建图时记录的增强开关值（"true"/"false"/空表示旧版本未记录） */
    private volatile String llmExtractAtBuild = "";
    /** 上次建图时记录的增强灰度比例：-1 表示旧版本未记录，需重建一次 */
    private volatile int enrichGrayPercentAtBuild = -1;
    private volatile String documentHash = "";
    private volatile String extractVersion = "";
    private volatile String lexiconVersion = "";
    private volatile String builtAt = "";

    private final Object buildLock = new Object();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "knowledge-graph-build");
        thread.setDaemon(true);
        return thread;
    });

    /** 增强并发度：单切片模型调用实测约 25s，6 路并发才能把 48 条压进 5 分钟 */
    @Value("${care.rag.graph.enrich.concurrency:6}")
    private int enrichConcurrency = 6;

    /** 单切片增强超时：超时即放弃该切片，用规则抽取结果继续 */
    @Value("${care.rag.graph.enrich.timeout-seconds:10}")
    private int enrichTimeoutSeconds = 10;

    /** 单次构建最多调用模型的切片数：预算上限，防止一次发布打满配额 */
    @Value("${care.rag.graph.enrich.max-calls:48}")
    private int enrichMaxCalls = 48;

    /** 最近一次增强统计，供 stats 与验收查看 */
    private volatile EnrichReport enrichReport = EnrichReport.none();

    /** 增强悬空边阈值：模型返回的边指向不存在的节点时，超过该比例即整体回退到纯规则图 */
    @Value("${care.rag.graph.max-dangling-ratio:0.01}")
    private double maxDanglingRatio = 0.01;

    /** 最近一次构建中模型增强边的悬空比例 */
    private volatile double lastLlmDanglingRatio = 0;

    // 累计口径：单次报告会被下一次覆盖，累计值用于发布观察与告警；不用 Micrometer 以保持零依赖
    private final AtomicLong enrichCandidatesTotal = new AtomicLong();
    private final AtomicLong enrichCallsTotal = new AtomicLong();
    private final AtomicLong enrichSuccessTotal = new AtomicLong();
    private final AtomicLong enrichTimedOutTotal = new AtomicLong();
    private final AtomicLong enrichFailedTotal = new AtomicLong();
    private final AtomicLong enrichBudgetSkippedTotal = new AtomicLong();
    private final AtomicLong enrichElapsedMsTotal = new AtomicLong();
    private final AtomicLong enrichProducedTotal = new AtomicLong();
    private final AtomicLong enrichEmptyTotal = new AtomicLong();
    /** 成本观测：增强累计 token 与估算成本，用于灰度期间按档核对预算 */
    private final AtomicLong enrichPromptTokensTotal = new AtomicLong();
    private final AtomicLong enrichCompletionTokensTotal = new AtomicLong();
    private final AtomicLong enrichLatencyMsTotal = new AtomicLong();
    private final DoubleAdder enrichEstimatedCostTotal = new DoubleAdder();
    /** 异步重建任务：taskId → 状态，仅保留最近若干条，避免无界增长 */
    private final Map<String, RebuildTask> tasks = new ConcurrentHashMap<>();

    @PostConstruct
    void init() {
        if (!enabled) {
            log.info("知识图谱功能已关闭（care.rag.graph.enabled=false），检索退回关键词+向量");
            return;
        }
        try {
            load();
        } catch (Exception e) {
            // 库表尚未迁移完成时不能拖垮启动，退化为空图（等价于未启用图谱检索）
            log.warn("知识图谱读取失败，将降级为关键词+向量检索：{}", e.getMessage());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void autoBuildIfAbsent() {
        if (!enabled || !autoBuild || !graph.empty()) {
            return;
        }
        executor.submit(() -> {
            try {
                rebuild(careKnowledgeService.library());
            } catch (Exception e) {
                log.warn("知识图谱自动构建失败，检索退回关键词+向量：{}", e.getMessage());
            }
        });
    }

    public boolean enabled() {
        return enabled;
    }

    /** 图是否可用：关闭开关、未构建或构建失败时返回 false，调用方退回原检索链路 */
    public boolean ready() {
        return enabled && !graph.empty();
    }

    public KnowledgeGraph graph() {
        return graph;
    }

    /** 从库里把节点与边读回内存；启动与重建后各一次 */
    public synchronized void load() {
        List<KnowledgeGraphNode> nodes = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT node_key, node_type, name, category, aliases, props_json, content_hash "
                        + "FROM knowledge_graph_node")) {
            nodes.add(new KnowledgeGraphNode(
                    text(row.get("node_key")), text(row.get("node_type")), text(row.get("name")),
                    text(row.get("category")), splitAliases(text(row.get("aliases"))),
                    parseProps(text(row.get("props_json"))), text(row.get("content_hash"))));
        }
        List<KnowledgeGraphEdge> edges = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT from_key, to_key, relation, weight, chunk_key, snippet, offset_start, "
                        + "offset_end, content_hash, props_json FROM knowledge_graph_edge")) {
            edges.add(new KnowledgeGraphEdge(
                    text(row.get("from_key")), text(row.get("to_key")), text(row.get("relation")),
                    doubleOf(row.get("weight")), text(row.get("chunk_key")), text(row.get("snippet")),
                    intOf(row.get("offset_start")), intOf(row.get("offset_end")),
                    text(row.get("content_hash")), parseProps(text(row.get("props_json")))));
        }
        this.graph = new KnowledgeGraph(nodes, edges);
        this.documentHash = meta(META_DOCUMENT_HASH);
        this.extractVersion = meta(META_EXTRACT_VERSION);
        this.lexiconVersion = meta(META_LEXICON_VERSION);
        this.builtAt = meta(META_BUILT_AT);
        this.llmExtractAtBuild = meta(META_LLM_EXTRACT);
        this.enrichGrayPercentAtBuild = parseGrayPercent(meta(META_ENRICH_GRAY_PERCENT));
        log.info("知识图谱加载完成：{} 个节点，{} 条边", nodes.size(), edges.size());
    }

    /**
     * 增量重建：未变更切片复用旧边，仅对新增/变更切片重抽；节点整体重建。
     * 文档哈希、抽取器版本、词表版本都未变时直接跳过，返回 {@code reused=true}。
     */
    public BuildReport rebuild(List<KnowledgeChunk> source) {
        if (!enabled) {
            return new BuildReport(0, 0, 0, 0, 0, true, "知识图谱功能已关闭");
        }
        synchronized (buildLock) {
            long start = System.currentTimeMillis();
            try {
                List<KnowledgeChunk> current = source == null ? List.of() : source;
                String lexiconVer = safeLexiconVersion();
                String hash = documentHash(current);
                // 增强关闭时灰度档位无意义，不参与跳过判定，避免关开关时因档位变化空跑一次重建
                boolean grayMatched = !llmExtract || enrichGrayPercent == enrichGrayPercentAtBuild;
                if (!graph.empty() && hash.equals(documentHash)
                        && KnowledgeGraphExtractor.VERSION.equals(extractVersion)
                        && lexiconVer.equals(lexiconVersion)
                        && String.valueOf(llmExtract).equalsIgnoreCase(llmExtractAtBuild)
                        && grayMatched) {
                    return new BuildReport(graph.nodes().size(), graph.edges().size(),
                            current.size(), 0, System.currentTimeMillis() - start, true,
                            "文档、抽取器与词表均未变化，跳过重建");
                }
                if (current.isEmpty()) {
                    clearAll();
                    this.graph = KnowledgeGraph.EMPTY;
                    upsertMeta(hash, lexiconVer);
                    return new BuildReport(0, 0, 0, 0, System.currentTimeMillis() - start, false,
                            "知识库为空，已清空图谱");
                }

                KnowledgeGraphExtractor.ReusePlan plan = KnowledgeGraphExtractor.planReuse(
                        current, existingChunkHashes());
                // 开关由关转开、或灰度档位变化时全部切片重抽：
                // 前者否则已建图的切片永远拿不到模型增强；后者否则新档位不生效，
                // 且缩档时出档切片遗留的模型边也要一并清掉
                boolean switchOn = llmExtract && !"true".equalsIgnoreCase(llmExtractAtBuild);
                boolean grayChanged = llmExtract && enrichGrayPercent != enrichGrayPercentAtBuild;
                if (switchOn || grayChanged) {
                    plan = new KnowledgeGraphExtractor.ReusePlan(List.of(), current,
                            plan.deleted(), plan.hashes());
                }
                Set<String> keepEdgeChunks = new LinkedHashSet<>();
                for (KnowledgeChunk chunk : plan.reused()) {
                    keepEdgeChunks.add(chunk.key());
                }
                KnowledgeLexicon lexicon = safeLexicon();
                KnowledgeGraphExtractor.Extraction extraction = KnowledgeGraphExtractor.extract(
                        current, lexicon, keepEdgeChunks);
                extraction = enrichIfNeeded(extraction, plan, lexicon);

                // D9：模型增强的边若指向不存在的节点，说明命名不稳定；超阈值则整体回退到纯规则图，
                // 避免「边静默消失」后图谱结构不完整。规则抽取结果不受影响。
                extraction = rollbackLlmIfDangling(extraction);

                replaceNodes(extraction.nodes());
                deleteEdgesOf(plan, keepEdgeChunks);
                insertEdges(extraction.edges());
                upsertMeta(hash, lexiconVer);
                load();

                long elapsed = System.currentTimeMillis() - start;
                log.info("知识图谱重建完成：{} 节点，{} 边（复用 {} 条，重抽 {} 条，删除 {} 条），耗时 {} ms",
                        extraction.nodes().size(), extraction.edges().size(), plan.reused().size(),
                        plan.reextract().size(), plan.deleted().size(), elapsed);
                String reason = switchOn ? "大模型增强开关由关转开，已强制全量重抽"
                        : grayChanged ? "图增强灰度比例变化，已强制全量重抽" : "";
                return new BuildReport(extraction.nodes().size(), extraction.edges().size(),
                        plan.reused().size(), plan.reextract().size(), elapsed, false, reason);
            } catch (Exception e) {
                // 构建失败不阻断问答：保留旧图（若有），本次返回失败报告
                log.warn("知识图谱重建失败，检索退回关键词+向量：{}", e.getMessage());
                return new BuildReport(graph.nodes().size(), graph.edges().size(), 0, 0,
                        System.currentTimeMillis() - start, false, "重建失败：" + e.getMessage());
            }
        }
    }

    /** 索引自检：节点/边数量、关系分布、版本与构建时间 */
    public Map<String, Object> stats() {
        Map<String, Object> data = new LinkedHashMap<>(graph.stats());
        data.put("enabled", enabled);
        data.put("autoBuild", autoBuild);
        data.put("ready", ready());
        data.put("documentHash", documentHash);
        data.put("extractVersion", extractVersion);
        data.put("currentExtractVersion", KnowledgeGraphExtractor.VERSION);
        data.put("lexiconVersion", lexiconVersion);
        data.put("llmExtract", llmExtract);
        data.put("llmExtractAtBuild", llmExtractAtBuild);
        data.put("enrichGrayPercent", enrichGrayPercent);
        data.put("enrichGrayPercentAtBuild", enrichGrayPercentAtBuild);
        data.put("builtAt", builtAt);
        data.put("enrich", Map.ofEntries(
                Map.entry("candidates", enrichReport.candidates()),
                Map.entry("called", enrichReport.called()),
                Map.entry("succeeded", enrichReport.succeeded()),
                Map.entry("produced", enrichReport.produced()),
                Map.entry("empty", enrichReport.empty()),
                Map.entry("timedOut", enrichReport.timedOut()),
                Map.entry("failed", enrichReport.failed()),
                Map.entry("budgetSkipped", enrichReport.budgetSkipped()),
                Map.entry("grayPercent", enrichGrayPercent),
                Map.entry("elapsedMs", enrichReport.elapsedMs()),
                Map.entry("concurrency", enrichConcurrency),
                Map.entry("timeoutSeconds", enrichTimeoutSeconds),
                Map.entry("maxCalls", enrichMaxCalls),
                // G4 成本观测：单次构建的 token 与估算成本，便于按灰度档位核对预算
                Map.entry("promptTokens", enrichReport.promptTokens()),
                Map.entry("completionTokens", enrichReport.completionTokens()),
                Map.entry("tokens", enrichReport.promptTokens() + enrichReport.completionTokens()),
                Map.entry("usageLatencyMs", enrichReport.latencyMs()),
                Map.entry("estimatedCost", enrichReport.estimatedCost())));
        data.put("danglingLlmRatio", lastLlmDanglingRatio);
        data.put("maxDanglingRatio", maxDanglingRatio);
        // 累计口径：candidates = called + budgetSkipped；called = succeeded + timedOut + failed
        data.put("enrichTotal", Map.ofEntries(
                Map.entry("candidates", enrichCandidatesTotal.get()),
                Map.entry("called", enrichCallsTotal.get()),
                Map.entry("succeeded", enrichSuccessTotal.get()),
                Map.entry("produced", enrichProducedTotal.get()),
                Map.entry("empty", enrichEmptyTotal.get()),
                Map.entry("timedOut", enrichTimedOutTotal.get()),
                Map.entry("failed", enrichFailedTotal.get()),
                Map.entry("budgetSkipped", enrichBudgetSkippedTotal.get()),
                Map.entry("elapsedMs", enrichElapsedMsTotal.get()),
                Map.entry("promptTokens", enrichPromptTokensTotal.get()),
                Map.entry("completionTokens", enrichCompletionTokensTotal.get()),
                Map.entry("tokens", enrichPromptTokensTotal.get() + enrichCompletionTokensTotal.get()),
                Map.entry("usageLatencyMs", enrichLatencyMsTotal.get()),
                Map.entry("estimatedCost", enrichEstimatedCostTotal.sum())));
        return data;
    }

    /**
     * D9：模型增强边的悬空率超阈值时，整体回退到纯规则图。
     * <p>
     * 悬空边指端点不在节点集合中的边，出现即说明模型给出的实体名与关系端点不一致；
     * 静默丢弃会让图谱结构残缺，因此按阈值整批回退，并保留比例供 stats 与告警使用。
     */
    private KnowledgeGraphExtractor.Extraction rollbackLlmIfDangling(
            KnowledgeGraphExtractor.Extraction extraction) {
        List<KnowledgeGraphEdge> llmEdges = new ArrayList<>();
        for (KnowledgeGraphEdge edge : extraction.edges()) {
            if (isLlmSource(edge.props())) {
                llmEdges.add(edge);
            }
        }
        if (llmEdges.isEmpty()) {
            this.lastLlmDanglingRatio = 0;
            return extraction;
        }
        Set<String> nodeKeys = new LinkedHashSet<>();
        for (KnowledgeGraphNode node : extraction.nodes()) {
            nodeKeys.add(node.key());
        }
        long dangling = llmEdges.stream()
                .filter(edge -> !nodeKeys.contains(edge.fromKey()) || !nodeKeys.contains(edge.toKey()))
                .count();
        double ratio = (double) dangling / llmEdges.size();
        this.lastLlmDanglingRatio = ratio;
        if (ratio <= maxDanglingRatio) {
            return extraction;
        }
        List<KnowledgeGraphNode> nodes = extraction.nodes().stream()
                .filter(node -> !isLlmSource(node.props()))
                .toList();
        List<KnowledgeGraphEdge> edges = extraction.edges().stream()
                .filter(edge -> !isLlmSource(edge.props()))
                .toList();
        log.warn("模型增强悬空边比例 {}% 超过阈值 {}%，本次构建回退为纯规则图（丢弃 {} 条边、{} 个节点）",
                Math.round(ratio * 10000) / 100.0, Math.round(maxDanglingRatio * 10000) / 100.0,
                extraction.edges().size() - edges.size(), extraction.nodes().size() - nodes.size());
        return new KnowledgeGraphExtractor.Extraction(nodes, edges, extraction.chunks());
    }

    private static boolean isLlmSource(Map<String, Object> props) {
        return props != null && "llm".equals(props.get("source"));
    }

    /** 边的业务身份：起点 + 终点 + 关系 + 切片，用于规则边与模型边去重 */
    private static String edgeIdentity(KnowledgeGraphEdge edge) {
        return edge.fromKey() + '|' + edge.toKey() + '|' + edge.relation() + '|' + edge.chunkKey();
    }

    /**
     * D14：清理模型补充的节点与边，返回清理条数（边 + 节点）。
     * <p>
     * 只删 {@code props.source=llm} 的记录：回链到词表实体的节点在写库时已被词表节点占用键位，
     * 不会命中，因此清理不会误删人工词表建的图。清理后立即重载，检索无需重启。
     */
    public int clearLlmData() {
        synchronized (buildLock) {
            int edges = jdbc.update("DELETE FROM knowledge_graph_edge WHERE props_json LIKE ?",
                    "%\"source\":\"llm\"%");
            int nodes = jdbc.update("DELETE FROM knowledge_graph_node WHERE props_json LIKE ?",
                    "%\"source\":\"llm\"%");
            load();
            log.info("已清理模型增强数据：{} 条边，{} 个节点", edges, nodes);
            return edges + nodes;
        }
    }

    /**
     * 异步重建：立即返回 taskId，构建在独立线程执行，避免管理端请求长时间挂起。
     * <p>
     * 增强开启且候选较多时单次构建可达数分钟，同步接口会顶到网关超时，
     * 因此运维入口应优先走这里，再用 {@link #task(String)} 轮询状态。
     */
    public String rebuildAsync(List<KnowledgeChunk> source) {
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        long startedAt = System.currentTimeMillis();
        pruneTasks();
        tasks.put(id, new RebuildTask(id, "RUNNING", startedAt, 0, null, ""));
        executor.submit(() -> {
            try {
                BuildReport report = rebuild(source);
                tasks.put(id, new RebuildTask(id, "DONE", startedAt,
                        System.currentTimeMillis(), report, ""));
            } catch (Exception e) {
                tasks.put(id, new RebuildTask(id, "FAILED", startedAt,
                        System.currentTimeMillis(), null, e.getMessage()));
            }
        });
        return id;
    }

    /** 查询异步重建任务；任务不存在或已被清理时返回 null */
    public RebuildTask task(String id) {
        return id == null ? null : tasks.get(id);
    }

    /** 只保留最近 20 条任务，避免高频调用把内存撑大 */
    private void pruneTasks() {
        if (tasks.size() < 20) {
            return;
        }
        tasks.entrySet().stream()
                .filter(entry -> !"RUNNING".equals(entry.getValue().state()))
                .sorted((left, right) -> Long.compare(left.getValue().startedAt(),
                        right.getValue().startedAt()))
                .limit(Math.max(0, tasks.size() - 19))
                .map(Map.Entry::getKey)
                .toList()
                .forEach(tasks::remove);
    }

    /** 仅测试用：绕过库表直接注入内存图，用于验证检索排序与路径 */
    void seed(KnowledgeGraph seeded) {
        this.graph = seeded == null ? KnowledgeGraph.EMPTY : seeded;
        this.documentHash = "seed";
        this.extractVersion = KnowledgeGraphExtractor.VERSION;
        this.lexiconVersion = "seed";
    }

    /**
     * 可选的大模型增强：只对词表命中不足 2 个实体的重抽切片调用，
     * 增强失败一律忽略，构建继续。
     */
    private KnowledgeGraphExtractor.Extraction enrichIfNeeded(
            KnowledgeGraphExtractor.Extraction extraction, KnowledgeGraphExtractor.ReusePlan plan,
            KnowledgeLexicon lexicon) {
        if (llmGraphEnricher == null || !llmGraphEnricher.available()) {
            return extraction;
        }
        List<KnowledgeChunk> candidates = new ArrayList<>();
        for (KnowledgeChunk chunk : plan.reextract()) {
            if (!inGrayScope(chunk.key())) {
                continue;
            }
            KnowledgeGraphExtractor.ChunkExtraction summary = extraction.chunks().get(chunk.key());
            if (summary == null || summary.entities().size() < 2) {
                candidates.add(chunk);
            }
        }
        int budget = Math.max(0, enrichMaxCalls);
        List<KnowledgeChunk> withinBudget = candidates.size() <= budget
                ? candidates : new ArrayList<>(candidates.subList(0, budget));
        long start = System.currentTimeMillis();

        List<KnowledgeGraphExtractor.Extraction> results = new ArrayList<>(withinBudget.size());
        int timedOut = 0;
        int failed = 0;
        int promptTokens = 0;
        int completionTokens = 0;
        long usageLatencyMs = 0;
        double estimatedCost = 0;
        if (!withinBudget.isEmpty()) {
            ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, enrichConcurrency), runnable -> {
                Thread thread = new Thread(runnable, "knowledge-graph-enrich");
                thread.setDaemon(true);
                return thread;
            });
            try {
                List<Future<LlmGraphEnricher.EnrichOutcome>> futures = new ArrayList<>(withinBudget.size());
                for (KnowledgeChunk chunk : withinBudget) {
                    futures.add(pool.submit(() -> llmGraphEnricher.enrichWithUsage(chunk, lexicon)));
                }
                long timeout = Math.max(1, enrichTimeoutSeconds);
                for (Future<LlmGraphEnricher.EnrichOutcome> future : futures) {
                    try {
                        LlmGraphEnricher.EnrichOutcome outcome = future.get(timeout, TimeUnit.SECONDS);
                        if (outcome == null) {
                            results.add(null);
                            continue;
                        }
                        results.add(outcome.extraction());
                        LlmGraphEnricher.Usage usage = outcome.usage();
                        if (usage != null) {
                            promptTokens += usage.promptTokens();
                            completionTokens += usage.completionTokens();
                            usageLatencyMs += usage.latencyMs();
                            estimatedCost += usage.estimatedCost();
                        }
                    } catch (TimeoutException e) {
                        // 单切片超时只放弃这一条，构建继续：超时比例由 stats 暴露
                        future.cancel(true);
                        timedOut++;
                    } catch (Exception e) {
                        failed++;
                    }
                }
            } finally {
                pool.shutdownNow();
            }
        }

        List<KnowledgeGraphNode> nodes = new ArrayList<>(extraction.nodes());
        Set<String> nodeKeys = new LinkedHashSet<>();
        for (KnowledgeGraphNode node : nodes) {
            nodeKeys.add(node.key());
        }
        List<KnowledgeGraphEdge> edges = new ArrayList<>(extraction.edges());
        Set<String> edgeKeys = new LinkedHashSet<>();
        for (KnowledgeGraphEdge edge : edges) {
            edgeKeys.add(edgeIdentity(edge));
        }
        int produced = 0;
        for (KnowledgeGraphExtractor.Extraction extra : results) {
            if (extra == null) {
                continue;
            }
            if (!extra.nodes().isEmpty() || !extra.edges().isEmpty()) {
                produced++;
            }
            for (KnowledgeGraphNode node : extra.nodes()) {
                if (nodeKeys.add(node.key())) {
                    nodes.add(node);
                }
            }
            for (KnowledgeGraphEdge edge : extra.edges()) {
                // 规则边优先：模型边与规则边落在同一（起点, 终点, 关系, 切片）时不覆盖，
                // 否则 D14 清理模型数据后会把被覆盖的规则边一并删掉，导致图谱缺失。
                if (edgeKeys.add(edgeIdentity(edge))) {
                    edges.add(edge);
                }
            }
        }
        int succeeded = withinBudget.size() - timedOut - failed;
        this.enrichReport = new EnrichReport(candidates.size(), withinBudget.size(), succeeded,
                produced, succeeded - produced, timedOut, failed,
                candidates.size() - withinBudget.size(), System.currentTimeMillis() - start,
                promptTokens, completionTokens, usageLatencyMs, estimatedCost);
        enrichCandidatesTotal.addAndGet(enrichReport.candidates());
        enrichCallsTotal.addAndGet(enrichReport.called());
        enrichSuccessTotal.addAndGet(enrichReport.succeeded());
        enrichTimedOutTotal.addAndGet(enrichReport.timedOut());
        enrichFailedTotal.addAndGet(enrichReport.failed());
        enrichBudgetSkippedTotal.addAndGet(enrichReport.budgetSkipped());
        enrichElapsedMsTotal.addAndGet(enrichReport.elapsedMs());
        enrichProducedTotal.addAndGet(enrichReport.produced());
        enrichEmptyTotal.addAndGet(enrichReport.empty());
        enrichPromptTokensTotal.addAndGet(promptTokens);
        enrichCompletionTokensTotal.addAndGet(completionTokens);
        enrichLatencyMsTotal.addAndGet(usageLatencyMs);
        enrichEstimatedCostTotal.add(estimatedCost);
        log.info("大模型图增强完成：候选 {}，调用 {}，成功 {}（有产出 {} / 空结果 {}），超时 {}，失败 {}，预算跳过 {}，耗时 {} ms，token {}/{}，估算成本 {}",
                enrichReport.candidates(), enrichReport.called(), enrichReport.succeeded(),
                enrichReport.produced(), enrichReport.empty(), enrichReport.timedOut(),
                enrichReport.failed(), enrichReport.budgetSkipped(), enrichReport.elapsedMs(),
                promptTokens, completionTokens, String.format("%.6f", estimatedCost));
        return new KnowledgeGraphExtractor.Extraction(List.copyOf(nodes), List.copyOf(edges),
                extraction.chunks());
    }

    /**
     * 灰度分桶：按 chunk_key 稳定哈希取模判断该切片是否落在增强范围内。
     * <p>
     * 同一 chunk_key 的判定跨构建、跨 JVM 一致，因此灰度档位不变时同一切片不会反复进出；
     * 档位抬升只会新纳入一部分切片，档位下降则出档切片在下一次全量重抽时退回纯规则图。
     */
    private boolean inGrayScope(String chunkKey) {
        int percent = Math.max(0, Math.min(100, enrichGrayPercent));
        if (percent <= 0) {
            return false;
        }
        if (percent >= 100) {
            return true;
        }
        return Math.floorMod((chunkKey == null ? "" : chunkKey).hashCode(), 100) < percent;
    }

    /** 读取建图时记录的灰度比例：缺失或非法（旧版本未记录）返回 -1，触发一次重建 */
    private static int parseGrayPercent(String value) {
        if (value == null || value.isBlank()) {
            return -1;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void replaceNodes(List<KnowledgeGraphNode> nodes) {
        jdbc.update("DELETE FROM knowledge_graph_node");
        List<Object[]> batch = new ArrayList<>();
        for (KnowledgeGraphNode node : nodes) {
            batch.add(new Object[]{node.key(), node.type(), node.name(), blank(node.category()),
                    String.join(",", node.aliases()), toJson(node.props()), blank(node.contentHash())});
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO knowledge_graph_node "
                    + "(node_key, node_type, name, category, aliases, props_json, content_hash) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?) "
                    + "ON DUPLICATE KEY UPDATE node_type = VALUES(node_type), name = VALUES(name), "
                    + "category = VALUES(category), aliases = VALUES(aliases), "
                    + "props_json = VALUES(props_json), content_hash = VALUES(content_hash)", batch);
        }
    }

    private void deleteEdgesOf(KnowledgeGraphExtractor.ReusePlan plan, Set<String> keepEdgeChunks) {
        Set<String> staleKeys = new LinkedHashSet<>();
        for (KnowledgeChunk chunk : plan.reextract()) {
            staleKeys.add(chunk.key());
        }
        staleKeys.addAll(plan.deleted());
        if (!staleKeys.isEmpty()) {
            List<Object> args = new ArrayList<>(staleKeys);
            jdbc.update("DELETE FROM knowledge_graph_edge WHERE chunk_key IN ("
                    + placeholders(staleKeys.size()) + ")", args.toArray());
            List<Object> chunkNodeArgs = new ArrayList<>();
            for (String key : plan.deleted()) {
                chunkNodeArgs.add(KnowledgeGraphNode.CHUNK_PREFIX + key);
            }
            if (!chunkNodeArgs.isEmpty()) {
                jdbc.update("DELETE FROM knowledge_graph_edge WHERE from_key IN ("
                                + placeholders(chunkNodeArgs.size()) + ") OR to_key IN ("
                                + placeholders(chunkNodeArgs.size()) + ")",
                        concat(chunkNodeArgs, chunkNodeArgs));
            }
        }
        if (!keepEdgeChunks.isEmpty()) {
            log.debug("复用 {} 条切片的旧边，不重复抽取", keepEdgeChunks.size());
        }
    }

    private void insertEdges(List<KnowledgeGraphEdge> edges) {
        String sql = "INSERT INTO knowledge_graph_edge "
                + "(edge_key, from_key, to_key, relation, weight, chunk_key, snippet, offset_start, "
                + "offset_end, content_hash, props_json) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE weight = VALUES(weight), snippet = VALUES(snippet), "
                + "offset_start = VALUES(offset_start), offset_end = VALUES(offset_end), "
                + "content_hash = VALUES(content_hash), props_json = VALUES(props_json)";
        List<Object[]> batch = new ArrayList<>();
        for (KnowledgeGraphEdge edge : edges) {
            batch.add(new Object[]{edge.edgeKey(), edge.fromKey(), edge.toKey(), edge.relation(),
                    edge.weight(), edge.chunkKey(), abbreviate(edge.snippet(), 480),
                    edge.offsetStart(), edge.offsetEnd(), blank(edge.contentHash()),
                    abbreviate(toJson(edge.props()), 950)});
            if (batch.size() >= EDGE_BATCH) {
                jdbc.batchUpdate(sql, batch);
                batch = new ArrayList<>();
            }
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate(sql, batch);
        }
    }

    private void clearAll() {
        jdbc.update("DELETE FROM knowledge_graph_edge");
        jdbc.update("DELETE FROM knowledge_graph_node");
        this.documentHash = "";
        this.extractVersion = "";
        this.lexiconVersion = "";
        this.builtAt = "";
        this.llmExtractAtBuild = "";
        this.enrichGrayPercentAtBuild = -1;
    }

    private Map<String, String> existingChunkHashes() {
        Map<String, String> map = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT node_key, content_hash FROM knowledge_graph_node WHERE node_type = 'CHUNK'")) {
            String key = text(row.get("node_key"));
            if (key.startsWith(KnowledgeGraphNode.CHUNK_PREFIX)) {
                key = key.substring(KnowledgeGraphNode.CHUNK_PREFIX.length());
            }
            if (!key.isEmpty()) {
                map.put(key, text(row.get("content_hash")));
            }
        }
        return map;
    }

    private KnowledgeLexicon safeLexicon() {
        try {
            KnowledgeLexicon lexicon = careKnowledgeService.lexiconSnapshot();
            return lexicon == null ? KnowledgeLexicon.defaults() : lexicon;
        } catch (Exception e) {
            log.warn("词表快照获取失败，图谱抽取退化为标签主题：{}", e.getMessage());
            return KnowledgeLexicon.defaults();
        }
    }

    private String safeLexiconVersion() {
        try {
            KnowledgeLexicon lexicon = careKnowledgeService.lexiconSnapshot();
            return lexicon == null ? "" : lexicon.version();
        } catch (Exception e) {
            return "";
        }
    }

    private void upsertMeta(String hash, String lexiconVer) {
        this.documentHash = hash;
        this.extractVersion = KnowledgeGraphExtractor.VERSION;
        this.lexiconVersion = lexiconVer;
        this.builtAt = String.valueOf(System.currentTimeMillis());
        this.llmExtractAtBuild = String.valueOf(llmExtract);
        this.enrichGrayPercentAtBuild = enrichGrayPercent;
        upsertIndexMeta(META_DOCUMENT_HASH, hash);
        upsertIndexMeta(META_EXTRACT_VERSION, KnowledgeGraphExtractor.VERSION);
        upsertIndexMeta(META_LEXICON_VERSION, lexiconVer);
        upsertIndexMeta(META_BUILT_AT, builtAt);
        upsertIndexMeta(META_LLM_EXTRACT, llmExtractAtBuild);
        upsertIndexMeta(META_ENRICH_GRAY_PERCENT, String.valueOf(enrichGrayPercent));
    }

    private void upsertIndexMeta(String key, String value) {
        jdbc.update("INSERT INTO knowledge_index_meta (meta_key, meta_value) VALUES (?, ?) "
                        + "ON DUPLICATE KEY UPDATE meta_value = VALUES(meta_value)",
                key, value == null ? "" : value);
    }

    private String meta(String key) {
        try {
            List<String> values = jdbc.queryForList(
                    "SELECT meta_value FROM knowledge_index_meta WHERE meta_key = ?",
                    String.class, key);
            return values.isEmpty() ? "" : values.get(0);
        } catch (Exception e) {
            return "";
        }
    }

    private Map<String, Object> parseProps(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String toJson(Map<String, Object> props) {
        try {
            return objectMapper.writeValueAsString(props == null ? Map.of() : props);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static List<String> splitAliases(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> aliases = new ArrayList<>();
        for (String alias : text.split(",")) {
            String trimmed = alias.trim();
            if (!trimmed.isEmpty() && !aliases.contains(trimmed)) {
                aliases.add(trimmed);
            }
        }
        return aliases;
    }

    private static Object[] concat(List<Object> left, List<Object> right) {
        List<Object> all = new ArrayList<>(left);
        all.addAll(right);
        return all.toArray();
    }

    private static String placeholders(int count) {
        StringBuilder sql = new StringBuilder();
        for (int i = 0; i < count; i++) {
            sql.append(i == 0 ? "?" : ", ?");
        }
        return sql.toString();
    }

    private static String documentHash(List<KnowledgeChunk> chunks) {
        StringBuilder text = new StringBuilder();
        for (KnowledgeChunk chunk : chunks) {
            text.append(KnowledgeGraphEdge.md5(chunk.text())).append('|');
        }
        return KnowledgeGraphEdge.md5(text.toString());
    }

    private static String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String blank(String text) {
        return text == null ? "" : text;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static int intOf(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static double doubleOf(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    /** 重建报告：节点/边数量、复用与重抽切片数、耗时、是否整体跳过 */
    public record BuildReport(int nodes, int edges, int reusedChunks, int extractedChunks,
                              long elapsedMs, boolean reused, String message) {
    }

    /**
     * 增强统计：called = succeeded + timedOut + failed；succeeded = produced + empty。
     * <p>成本字段（prompt/completion token、模型耗时、估算成本）为单次构建口径，累计值见 {@code stats.enrichTotal}。
     */
    public record EnrichReport(int candidates, int called, int succeeded, int produced, int empty,
                               int timedOut, int failed, int budgetSkipped, long elapsedMs,
                               int promptTokens, int completionTokens, long latencyMs, double estimatedCost) {

        /** 未启用增强时的零值 */
        public static EnrichReport none() {
            return new EnrichReport(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
    }

    /** 异步重建任务：RUNNING / DONE / FAILED */
    public record RebuildTask(String id, String state, long startedAt, long finishedAt,
                              BuildReport report, String error) {
    }
}
