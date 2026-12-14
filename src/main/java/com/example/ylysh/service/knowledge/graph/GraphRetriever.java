package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.knowledge.KnowledgeChunk;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.time.LocalDate;
import java.util.stream.Collectors;

/**
 * 图谱检索：实体链接 → 多跳遍历 → 带证据的关联链路。
 * <p>
 * 与向量检索的分工：向量解决「说法不同但意思相近」，图谱解决「同一条目里同时提到几个概念」、
 * 「A 和 B 同服有风险」这类需要跨节点关联的问题。检索结果里的每条链路都必须
 * 以 chunk 结尾、每一步带 chunkKey+snippet，{@link Result#pathCompleteness()} 直接给出可溯源比例。
 * <p>
 * 边界：没有词表种子时返回空（宁可不用，也不产生噪声）；图未构建或功能关闭时调用方无感降级。
 */
@Slf4j
@Service
public class GraphRetriever {

    /** 逐跳衰减：两跳关系的可信度应低于直接命中 */
    private static final double HOP_DECAY = 0.7;
    /** 低于此分不再扩展，避免为了凑链路而拉进弱相关节点 */
    private static final double MIN_PATH_SCORE = 0.05;
    private static final int MAX_PATHS = 64;
    private static final int MAX_PATHS_PER_CHUNK = 3;
    private static final int MAX_SEEDS = 8;
    private static final int MAX_RELATIONS = 24;

    private final KnowledgeGraphStore store;

    @Value("${care.rag.graph.enabled:true}")
    private boolean enabled = true;

    @Value("${care.rag.graph.max-hops:2}")
    private int maxHops = 2;
    /**
     * 检索期灰度比例：0–100，按 userId 稳定哈希分桶决定本次请求是否走图通道。
     * <p>0=图通道关闭（回滚位），100=全量；管理端调试与离线评测不受该开关限制。
     * <p>初始值来自配置；运行中可通过管理端接口原地调整（{@link #updateRetrievalGray(int)}），
     * 立即生效、无需重启或重建图谱。
     */
    @Value("${care.rag.graph.retrieval-gray-percent:0}")
    private volatile int retrievalGrayPercent = 0;

    /** 白名单账号：100% 命中图通道，用于演示与验收；单独计数，不混入普通用户的命中率 */
    private volatile Set<Long> retrievalWhitelist = Set.of();

    /** 排除账号：完全不参与检索期灰度对照（内部/测试账号），不计入任何观测 */
    private volatile Set<Long> retrievalExclude = Set.of();

    /** 当前档位来源：CONFIG=配置文件注入，RUNTIME=管理端运行时调整 */
    private volatile String retrievalGraySource = "CONFIG";
    /** 最近一次档位调整时间戳（毫秒） */
    private volatile long retrievalGrayUpdatedAt = System.currentTimeMillis();

    /** 检索期灰度观测：生产入口的调用总数、命中数与去重用户数，用于核对分桶比例与覆盖目标 */
    private final AtomicLong retrievalRequests = new AtomicLong();
    private final AtomicLong retrievalGrayHits = new AtomicLong();
    /** 白名单命中与普通之外的排除账号计数，便于核对样本是否被污染 */
    private final AtomicLong retrievalWhitelistHits = new AtomicLong();
    private final AtomicLong retrievalExcluded = new AtomicLong();
    /** 去重用户集合：请求用户、命中用户、当日活跃用户（对照统计只取普通用户） */
    private final Set<Long> retrievalRequestUsers = ConcurrentHashMap.newKeySet();
    private final Set<Long> retrievalHitUsers = ConcurrentHashMap.newKeySet();
    private final Set<Long> retrievalActiveUsersToday = ConcurrentHashMap.newKeySet();
    private volatile LocalDate retrievalStatDay = LocalDate.now();

    /** 配置注入：白名单账号列表（逗号分隔的 userId），运行中可被 {@link #updateRetrievalWhitelist(String)} 覆盖 */
    @Value("${care.rag.graph.retrieval-whitelist:}")
    public void initRetrievalWhitelist(String csv) {
        this.retrievalWhitelist = parseUserIds(csv);
    }

    /** 配置注入：排除账号列表（逗号分隔的 userId），运行中可被 {@link #updateRetrievalExclude(String)} 覆盖 */
    @Value("${care.rag.graph.retrieval-exclude:}")
    public void initRetrievalExclude(String csv) {
        this.retrievalExclude = parseUserIds(csv);
    }

    @Value("${care.rag.graph.max-nodes:48}")
    private int maxNodes = 48;

    /**
     * 生产构造器：必须显式标注 {@code @Autowired}。
     * <p>
     * 本类同时保留了无参的关闭态构造器（{@link #disabled()}），若此处不显式指定，
     * Spring 会优先选中无参构造器，导致 {@code store} 为 null、图谱检索在线上恒为空，
     * 而离线单测手动 new 实例时不暴露该问题。{@code GraphRetrieverWiringTest} 对此做回归保护。
     */
    @Autowired
    public GraphRetriever(KnowledgeGraphStore store) {
        this.store = store;
    }

    /** 关闭态实例：返回空结果，供兼容构造器与开关关闭时使用 */
    private GraphRetriever() {
        this.store = null;
        this.enabled = false;
    }

    public static GraphRetriever disabled() {
        return new GraphRetriever();
    }

    public boolean ready() {
        try {
            return enabled && store != null && store.ready();
        } catch (Exception e) {
            return false;
        }
    }

    public Result search(String question, int topN) {
        return search(question, topN, maxHops);
    }

    /**
     * 多跳检索。
     *
     * @param question 用户问题（原话，内部归一化后做实体链接）
     * @param topN     返回切片上限
     * @param hops     最大跳数（默认 2）
     */
    public Result search(String question, int topN, int hops) {
        if (!ready()) {
            return Result.EMPTY;
        }
        String normalized = normalize(question);
        if (normalized.length() < 2) {
            return Result.EMPTY;
        }
        try {
            KnowledgeGraph graph = store.graph();
            if (graph == null || graph.empty()) {
                return Result.EMPTY;
            }
            List<Seed> seeds = link(graph, normalized);
            if (seeds.isEmpty()) {
                return Result.EMPTY;
            }
            int limit = Math.max(topN, 1);
            int maxHop = Math.max(1, Math.min(hops, maxHops));
            return traverse(graph, seeds, limit, maxHop);
        } catch (Exception e) {
            // 图结构异常不能拖垮问答：本次返回空，调用方继续用向量+关键词
            log.warn("图谱检索失败，本次退回关键词+向量：{}", e.getMessage());
            return Result.EMPTY;
        }
    }

    /**
     * 生产入口：白名单/排除名单优先，其余按 {@code userId} 分桶判断是否走图通道。
     * <p>管理端调试（{@link #search(String, int, int)}）与离线评测不经过灰度，保证验收工具不受开关影响。
     *
     * @param userId 当前用户 ID；为空时退化为按问题文本分桶，保证同一问题结果稳定
     */
    public Result search(String question, int topN, Long userId) {
        if (userId != null && retrievalExclude.contains(userId)) {
            // 内部/测试账号不进对照样本，也不产生任何观测数据
            retrievalExcluded.incrementAndGet();
            return Result.EMPTY;
        }
        if (userId != null && retrievalWhitelist.contains(userId)) {
            // 白名单 100% 命中，但单独计数，避免抬高普通用户的实际命中率
            retrievalWhitelistHits.incrementAndGet();
            return search(question, topN);
        }
        retrievalRequests.incrementAndGet();
        recordRequestUser(userId);
        if (!inGrayScope(userId, question)) {
            return Result.EMPTY;
        }
        retrievalGrayHits.incrementAndGet();
        if (userId != null) {
            retrievalHitUsers.add(userId);
        }
        return search(question, topN);
    }

    /**
     * 检索期分桶：主维度 userId 稳定哈希，未登录按 question 兜底。
     * <p>与构建期 {@code enrich.gray-percent} 使用相互独立的分桶键，互不影响。
     */
    public boolean inGrayScope(Long userId, String question) {
        if (retrievalGrayPercent <= 0) {
            return false;
        }
        if (retrievalGrayPercent >= 100) {
            return true;
        }
        int key = userId != null ? userId.hashCode()
                : (question == null || question.isBlank() ? "" : question).hashCode();
        return Math.floorMod(key, 100) < retrievalGrayPercent;
    }

    /**
     * D1：运行时调整检索期灰度档位，立即生效，无需重启或重建图谱。
     * <p>配置值仍作为进程启动时的初始值；运行中调整后重启会回到配置文件值。
     *
     * @throws IllegalArgumentException 取值不在 0–100 时抛出，由调用方转为参数错误
     */
    public int updateRetrievalGray(int percent) {
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("retrieval-gray-percent 必须在 0–100 之间");
        }
        int previous = this.retrievalGrayPercent;
        this.retrievalGrayPercent = percent;
        this.retrievalGraySource = "RUNTIME";
        this.retrievalGrayUpdatedAt = System.currentTimeMillis();
        log.info("检索期灰度档位已热更新：{} -> {}（操作入口：管理端）", previous, percent);
        return percent;
    }

    /** D4：设置白名单账号（逗号分隔的 userId），立即生效；非法条目跳过并告警 */
    public Set<Long> updateRetrievalWhitelist(String csv) {
        Set<Long> parsed = parseUserIds(csv);
        this.retrievalWhitelist = parsed;
        log.info("检索期白名单账号已更新：{} 个（ids={}）", parsed.size(), parsed);
        return parsed;
    }

    /** D4：设置排除账号（逗号分隔的 userId），立即生效；非法条目跳过并告警 */
    public Set<Long> updateRetrievalExclude(String csv) {
        Set<Long> parsed = parseUserIds(csv);
        this.retrievalExclude = parsed;
        log.info("检索期排除账号已更新：{} 个（ids={}）", parsed.size(), parsed);
        return parsed;
    }

    /** D5：清空检索期观测（切换档位后按档重新统计时调用），不影响构建期数据 */
    public void resetRetrievalStats() {
        retrievalRequests.set(0);
        retrievalGrayHits.set(0);
        retrievalWhitelistHits.set(0);
        retrievalExcluded.set(0);
        retrievalRequestUsers.clear();
        retrievalHitUsers.clear();
        retrievalActiveUsersToday.clear();
        retrievalStatDay = LocalDate.now();
        log.info("检索期灰度观测已清零");
    }

    /** 检索期灰度观测：档位、命中率、去重用户覆盖与白名单/排除计数 */
    public Map<String, Object> stats() {
        rolloverStatDayIfNeeded(LocalDate.now());
        long requests = retrievalRequests.get();
        long hits = retrievalGrayHits.get();
        long requestUsers = retrievalRequestUsers.size();
        long hitUsers = retrievalHitUsers.size();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("retrievalGrayPercent", retrievalGrayPercent);
        data.put("retrievalGraySource", retrievalGraySource);
        data.put("retrievalGrayUpdatedAt", retrievalGrayUpdatedAt);
        data.put("retrievalRequests", requests);
        data.put("retrievalGrayHits", hits);
        data.put("retrievalGrayHitRate", requests == 0 ? 0.0 : (double) hits / requests);
        data.put("retrievalUsers", requestUsers);
        data.put("retrievalHitUsers", hitUsers);
        data.put("retrievalHitUserRate", requestUsers == 0 ? 0.0 : (double) hitUsers / requestUsers);
        data.put("retrievalActiveUsersToday", retrievalActiveUsersToday.size());
        data.put("retrievalWhitelistHits", retrievalWhitelistHits.get());
        data.put("retrievalWhitelistSize", retrievalWhitelist.size());
        data.put("retrievalExcluded", retrievalExcluded.get());
        data.put("retrievalExcludeSize", retrievalExclude.size());
        return data;
    }

    private void recordRequestUser(Long userId) {
        if (userId == null) {
            return;
        }
        rolloverStatDayIfNeeded(LocalDate.now());
        retrievalRequestUsers.add(userId);
        retrievalActiveUsersToday.add(userId);
    }

    private void rolloverStatDayIfNeeded(LocalDate today) {
        if (today.equals(retrievalStatDay)) {
            return;
        }
        synchronized (this) {
            if (today.equals(retrievalStatDay)) {
                return;
            }
            retrievalActiveUsersToday.clear();
            retrievalStatDay = today;
        }
    }

    private static Set<Long> parseUserIds(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        Set<Long> ids = Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .map(item -> {
                    try {
                        return Long.valueOf(item);
                    } catch (NumberFormatException e) {
                        log.warn("检索期账号名单存在非法 userId，已跳过：{}", item);
                        return null;
                    }
                })
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return Set.copyOf(ids);
    }

    /** 实体链接：节点 name/aliases 在问题中出现即建立种子，长别名优先、最多 8 个 */
    private List<Seed> link(KnowledgeGraph graph, String normalized) {
        List<Seed> seeds = new ArrayList<>();
        for (KnowledgeGraphNode node : graph.nodes()) {
            if (node.isChunk()) {
                continue;
            }
            String matched = "";
            for (String alias : node.aliases()) {
                if (alias == null || alias.length() < 2 || !normalized.contains(alias)) {
                    continue;
                }
                if (alias.length() > matched.length()) {
                    matched = alias;
                }
            }
            if (!matched.isEmpty()) {
                seeds.add(new Seed(node.key(), node.name(), node.type(), matched, seedWeight(node)));
            }
        }
        seeds.sort((left, right) -> Integer.compare(right.alias().length(), left.alias().length()));
        return seeds.size() <= MAX_SEEDS ? List.copyOf(seeds)
                : List.copyOf(seeds.subList(0, MAX_SEEDS));
    }

    private double seedWeight(KnowledgeGraphNode node) {
        return switch (node.type()) {
            case KnowledgeGraphNode.TYPE_ENTITY -> {
                Object weight = node.props().get("weight");
                double value = weight instanceof Number number ? number.doubleValue() : 16;
                yield Math.max(0.4, Math.min(1.0, value / 32.0));
            }
            case KnowledgeGraphNode.TYPE_CONCEPT -> 0.7;
            case KnowledgeGraphNode.TYPE_TOPIC -> 0.5;
            default -> 0.4;
        };
    }

    private Result traverse(KnowledgeGraph graph, List<Seed> seeds, int topN, int hops) {
        Deque<State> queue = new ArrayDeque<>();
        Map<String, Double> bestScore = new HashMap<>();
        for (Seed seed : seeds) {
            queue.add(new State(seed.key(), List.of(), List.of(seed.name()), seed.weight(), 0));
            bestScore.put(seed.key(), seed.weight());
        }
        Map<String, List<Path>> pathsByChunk = new LinkedHashMap<>();
        Map<String, Set<String>> chunkSeeds = new LinkedHashMap<>();
        Map<String, Relation> relations = new LinkedHashMap<>();
        Set<String> usedNodes = new LinkedHashSet<>();
        int totalPaths = 0;
        int nodesExpanded = 0;

        while (!queue.isEmpty() && totalPaths < MAX_PATHS && nodesExpanded < maxNodes) {
            State state = queue.poll();
            nodesExpanded++;
            if (state.hops() >= hops) {
                continue;
            }
            for (KnowledgeGraphEdge edge : graph.neighbors(state.nodeKey())) {
                String other = edge.fromKey().equals(state.nodeKey()) ? edge.toKey() : edge.fromKey();
                if (other.equals(state.nodeKey()) || visited(state, other)) {
                    continue;
                }
                double score = state.score() * KnowledgeGraphEdge.weightOf(edge.relation()) * HOP_DECAY;
                if (score < MIN_PATH_SCORE) {
                    continue;
                }
                Evidence evidence = evidence(edge, graph);
                Step step = new Step(state.nodeKey(), edge.relation(), other, evidence);
                List<Step> steps = append(state.steps(), step);
                boolean complete = stepsComplete(graph, steps);
                if (other.startsWith(KnowledgeGraphNode.CHUNK_PREFIX)) {
                    String chunkNodeKey = other;
                    if (graph.chunk(chunkNodeKey) != null && totalPaths < MAX_PATHS) {
                        Path path = new Path(state.seedNames(), steps, score, complete);
                        List<Path> chunkPathList = pathsByChunk.computeIfAbsent(chunkNodeKey,
                                key -> new ArrayList<>());
                        if (chunkPathList.size() < MAX_PATHS_PER_CHUNK) {
                            chunkPathList.add(path);
                            totalPaths++;
                            chunkSeeds.computeIfAbsent(chunkNodeKey, key -> new LinkedHashSet<>())
                                    .addAll(state.seedNames());
                            usedNodes.add(edge.fromKey());
                            usedNodes.add(edge.toKey());
                            relations.putIfAbsent(relationKey(edge),
                                    new Relation(edge.fromKey(), edge.relation(), edge.toKey(),
                                            edge.weight(), evidence));
                        }
                    }
                    // 切片既是路径终点，也可以继续沿同主题边走到相关条目
                }
                Double best = bestScore.get(other);
                if (best != null && score <= best * 0.95) {
                    continue;
                }
                bestScore.put(other, score);
                queue.add(new State(other, steps, state.seedNames(), score, state.hops() + 1));
            }
        }

        List<ScoredChunk> chunks = new ArrayList<>();
        for (Map.Entry<String, List<Path>> entry : pathsByChunk.entrySet()) {
            KnowledgeChunk chunk = graph.chunk(entry.getKey());
            if (chunk == null) {
                continue;
            }
            List<Path> paths = entry.getValue();
            double best = paths.stream().mapToDouble(Path::score).max().orElse(0);
            Set<String> matched = chunkSeeds.getOrDefault(entry.getKey(), Set.of());
            double score = best + 0.2 * Math.max(matched.size() - 1, 0);
            chunks.add(new ScoredChunk(chunk, round(score), matched.size(), List.copyOf(paths),
                    List.copyOf(matched)));
        }
        chunks.sort((left, right) -> {
            int byScore = Double.compare(right.score(), left.score());
            if (byScore != 0) {
                return byScore;
            }
            int bySeeds = Integer.compare(right.seedCount(), left.seedCount());
            return bySeeds != 0 ? bySeeds : left.chunk().title().compareTo(right.chunk().title());
        });
        if (chunks.size() > topN * 2) {
            chunks = new ArrayList<>(chunks.subList(0, topN * 2));
        }
        List<Relation> relationList = new ArrayList<>(relations.values());
        if (relationList.size() > MAX_RELATIONS) {
            relationList = relationList.subList(0, MAX_RELATIONS);
        }
        List<Path> allPaths = new ArrayList<>();
        for (List<Path> paths : pathsByChunk.values()) {
            allPaths.addAll(paths);
        }
        return new Result(List.copyOf(seeds), List.copyOf(chunks), List.copyOf(relationList),
                List.copyOf(allPaths));
    }

    private boolean visited(State state, String nodeKey) {
        for (Step step : state.steps()) {
            if (step.from().equals(nodeKey) || step.to().equals(nodeKey)) {
                return true;
            }
        }
        return false;
    }

    private boolean stepsComplete(KnowledgeGraph graph, List<Step> steps) {
        for (Step step : steps) {
            Evidence evidence = step.evidence();
            if (evidence == null || evidence.chunkKey().isEmpty() || evidence.snippet().isEmpty()
                    || !graph.locateEvidence(evidence.chunkKey(), evidence.snippet())) {
                return false;
            }
        }
        return true;
    }

    private Evidence evidence(KnowledgeGraphEdge edge, KnowledgeGraph graph) {
        KnowledgeChunk chunk = graph.chunk(KnowledgeGraphNode.CHUNK_PREFIX + edge.chunkKey());
        return new Evidence(edge.chunkKey(), chunk == null ? "" : chunk.title(), edge.snippet(),
                chunk == null ? "" : chunk.source(), chunk == null ? "" : chunk.issuer(),
                chunk == null ? "" : chunk.reviewedAt(),
                chunk == null ? "" : chunk.evidenceLevel(), edge.offsetStart(), edge.offsetEnd());
    }

    private static String relationKey(KnowledgeGraphEdge edge) {
        return edge.fromKey() + "|" + edge.relation() + "|" + edge.toKey() + "|" + edge.chunkKey();
    }

    private static List<Step> append(List<Step> steps, Step step) {
        List<Step> result = new ArrayList<>(steps.size() + 1);
        result.addAll(steps);
        result.add(step);
        return List.copyOf(result);
    }

    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }

    /** 归一化：去空白与标点，保留中文、字母与数字，与知识库检索口径一致 */
    static String normalize(String text) {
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

    /** 遍历状态：当前节点、已走步骤、来源种子与累计分数 */
    private record State(String nodeKey, List<Step> steps, List<String> seedNames, double score,
                         int hops) {
    }

    /** 图谱检索结果：种子、切片、关系与完整路径 */
    public record Result(List<Seed> seeds, List<ScoredChunk> chunks, List<Relation> relations,
                         List<Path> paths) {

        /** 空结果常量；关闭、未构建或无种子时返回，调用方无感降级 */
        public static final Result EMPTY = new Result(List.of(), List.of(), List.of(), List.of());

        public boolean empty() {
            return chunks.isEmpty();
        }

        /** 完整证据路径 / 全部路径；无路径时为 0 */
        public double pathCompleteness() {
            if (paths.isEmpty()) {
                return 0;
            }
            long complete = paths.stream().filter(Path::complete).count();
            return Math.round(complete / (double) paths.size() * 1000) / 1000.0;
        }

        /** 查询改写建议：种子名 + 词表 related，原话里已出现的词不重复 */
        public String expandedQuery(String original) {
            String source = original == null ? "" : original;
            LinkedHashSet<String> words = new LinkedHashSet<>();
            for (Seed seed : seeds) {
                if (seed.name().length() >= 2 && !source.contains(seed.name())) {
                    words.add(seed.name());
                }
            }
            StringBuilder expanded = new StringBuilder(source);
            for (String word : words) {
                if (expanded.length() + word.length() > 60) {
                    break;
                }
                expanded.append(' ').append(word);
            }
            return expanded.toString().trim();
        }

        /** 种子名集合，供响应与调试展示 */
        public List<String> seedNames() {
            List<String> names = new ArrayList<>();
            for (Seed seed : seeds) {
                names.add(seed.name());
            }
            return names;
        }
    }

    /** 实体链接种子 */
    public record Seed(String key, String name, String type, String alias, double weight) {
    }

    /** 带路径的切片命中；seedCount 参与多概念交叉排序 */
    public record ScoredChunk(KnowledgeChunk chunk, double score, int seedCount,
                              List<Path> paths, List<String> matchedEntities) {
    }

    /** 关联关系（去重后供响应展示） */
    public record Relation(String from, String relation, String to, double weight,
                           Evidence evidence) {
    }

    /** 一条从种子到切片的关联链路 */
    public record Path(List<String> seeds, List<Step> steps, double score, boolean complete) {
    }

    /** 链路中的一步：起点、关系、终点与原文证据 */
    public record Step(String from, String relation, String to, Evidence evidence) {
    }

    /** 原文证据：切片、片段、来源与偏移，保证每条关系都能人工核对 */
    public record Evidence(String chunkKey, String chunkTitle, String snippet, String source,
                           String issuer, String reviewedAt, String evidenceLevel,
                           int offsetStart, int offsetEnd) {
    }
}
