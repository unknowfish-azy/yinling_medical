package com.example.ylysh.service.rag.cache;

import com.example.ylysh.common.SharedStateService;
import com.example.ylysh.service.rag.RagAnswerService.RagAnswer;
import com.example.ylysh.service.rag.RagQueryPlanner;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.LongAdder;

/**
 * RAG 语义答案缓存（P1）。
 * <p>
 * 高频重复提问（如「漏服了怎么办」）走完整链路要付出检索 + 一次大模型调用，
 * 而同一问题在知识版本不变时答案应当稳定。本缓存把<b>可溯源</b>的答案按
 * 「归一化问题 + 老人范围 + 知识版本」做精确键复用，命中即跳过整条链路。
 * <p>
 * 设计约束（与设计方案 §4.1 对齐）：
 * <ul>
 *   <li><b>只缓存安全答案</b>：{@code grounded} 且引用里带 {@code chunkKey} 才写入；
 *       拒答/寒暄天然没有 chunkKey，不会被缓存；</li>
 *   <li><b>两级键</b>：精确级已实现；近似级（向量近邻，阈值取 {@link Policy#similarityThreshold()}）
 *       为预留扩展点 {@link #lookupNeighbor}，默认不启用，不影响当前行为；</li>
 *   <li><b>灰度可控</b>：按 SHA-256 摘要稳定取模，读与写用同一份判定，保证同一问题要么
 *       始终走缓存、要么始终不走，不会出现「写了不读」的浪费；</li>
 *   <li><b>失效自然</b>：键含知识版本，重建/变更知识库后 bump 版本即整体失效；
 *       另提供 {@link #delete} 做单条手动失效；</li>
 *   <li><b>降级不阻塞</b>：存储后端不可用、JSON 损坏、摘要算法缺失一律视为未命中，
 *       主链路照常执行；</li>
 *   <li><b>开关默认关</b>：{@code care.rag.cache.semantic.enabled=false}，关闭时零行为变化。</li>
 * </ul>
 * 独立成类并抽出 {@link Policy} 参数对象，是为了能脱离 Spring 上下文做单元测试。
 */
@Slf4j
@Component
public class RagSemanticCache {

    /** 键前缀：与限流键（ylysh:rate:）隔离，避免互相覆盖 */
    private static final String KEY_PREFIX = "ylysh:rag:sem:";

    /** 值前缀：携带格式版本，跨部署版本读到旧格式直接丢弃而不是解析报错 */
    private static final String VALUE_PREFIX = "v1:";

    private final SharedStateService sharedState;
    private final ObjectMapper objectMapper;
    private final MessageDigestSupplier digestSupplier;

    /** 命中/未命中/写入/失败计数，供命中率观测；重启清零 */
    private final LongAdder hits = new LongAdder();
    private final LongAdder misses = new LongAdder();
    private final LongAdder stores = new LongAdder();
    private final LongAdder failures = new LongAdder();

    @Value("${care.rag.cache.semantic.enabled:false}")
    private boolean enabled;

    @Value("${care.rag.cache.semantic.ttl-seconds:300}")
    private int ttlSeconds;

    @Value("${care.rag.cache.semantic.gray-percent:10}")
    private int grayPercent;

    /** 近似级阈值：当前仅作为预留扩展点的开关（1.0 表示不做近似匹配），不参与精确键计算 */
    @Value("${care.rag.cache.semantic.similarity-threshold:0.95}")
    private double similarityThreshold;

    /** 知识版本：知识库重建/条目批量变更后 bump 即整体失效 */
    @Value("${care.rag.cache.semantic.knowledge-version:v0}")
    private String knowledgeVersion;

    @Autowired
    public RagSemanticCache(SharedStateService sharedState) {
        this(sharedState, new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false),
                () -> MessageDigest.getInstance("SHA-256"));
    }

    /**
     * 测试用构造器：允许注入失败的摘要提供者与自定义序列化器，覆盖异常场景。
     */
    RagSemanticCache(SharedStateService sharedState, ObjectMapper objectMapper,
                     MessageDigestSupplier digestSupplier) {
        this.sharedState = sharedState;
        this.objectMapper = objectMapper;
        this.digestSupplier = digestSupplier;
    }

    /**
     * 查缓存。命中返回带 {@code retrieval.cacheHit=true} 的答案副本，{@code latencyMs} 记为本次查缓存耗时。
     */
    public Optional<RagAnswer> lookup(String question, Long elderId) {
        return lookup(question, elderId, policy());
    }

    Optional<RagAnswer> lookup(String question, Long elderId, Policy policy) {
        if (!policy.enabled() || policy.ttlSeconds() <= 0 || sharedState == null) {
            return Optional.empty();
        }
        String normalized = normalize(question);
        if (!inGrayScope(normalized, policy.grayPercent())) {
            return Optional.empty();
        }
        String key = key(normalized, elderId, policy.knowledgeVersion());
        if (key == null) {
            return Optional.empty();
        }
        long start = System.currentTimeMillis();
        String raw;
        try {
            raw = sharedState.get(key);
        } catch (Exception e) {
            // 后端抖动不能拖垮问答：视为未命中，主链路继续
            log.warn("语义缓存读取失败，本次视为未命中：{}", e.getMessage());
            misses.increment();
            failures.increment();
            return Optional.empty();
        }
        if (raw == null) {
            misses.increment();
            return lookupNeighbor(normalized, elderId, policy, start);
        }
        if (!raw.startsWith(VALUE_PREFIX)) {
            sharedState.delete(key);
            misses.increment();
            return Optional.empty();
        }
        try {
            CachedAnswer cached = objectMapper.readValue(
                    raw.substring(VALUE_PREFIX.length()), CachedAnswer.class);
            RagAnswer answer = cached.toAnswer(elapsedMs(start));
            hits.increment();
            return Optional.of(markCached(answer));
        } catch (Exception e) {
            // 值损坏（版本不兼容/被截断）时清掉该键，宁可重算也不返回坏数据
            log.warn("语义缓存反序列化失败，已丢弃该条目：{}", e.getMessage());
            sharedState.delete(key);
            misses.increment();
            failures.increment();
            return Optional.empty();
        }
    }

    /**
     * 写缓存。只在开关打开、TTL 有效、灰度命中且答案可溯源时写入。
     */
    public void store(String question, Long elderId, RagAnswer answer) {
        store(question, elderId, answer, policy());
    }

    void store(String question, Long elderId, RagAnswer answer, Policy policy) {
        if (!policy.enabled() || policy.ttlSeconds() <= 0 || sharedState == null) {
            return;
        }
        if (!isCacheable(answer)) {
            return;
        }
        String normalized = normalize(question);
        if (!inGrayScope(normalized, policy.grayPercent())) {
            return;
        }
        String key = key(normalized, elderId, policy.knowledgeVersion());
        if (key == null) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(CachedAnswer.from(answer));
            sharedState.put(key, VALUE_PREFIX + json, policy.ttlSeconds() * 1000L);
            stores.increment();
        } catch (Exception e) {
            log.warn("语义缓存写入失败，本次不缓存：{}", e.getMessage());
            failures.increment();
        }
    }

    /**
     * 手动失效某问题（管理端纠正答案、或知识条目变更后调用）。
     *
     * @return 是否确实删除了一条缓存
     */
    public boolean delete(String question, Long elderId) {
        return delete(question, elderId, policy());
    }

    boolean delete(String question, Long elderId, Policy policy) {
        String key = key(normalize(question), elderId, policy.knowledgeVersion());
        if (key == null || sharedState == null) {
            return false;
        }
        return sharedState.delete(key);
    }

    /** 命中率与写入量快照，供命中率观测（后续可并入管理端统计接口） */
    public Map<String, Object> stats() {
        long hit = hits.sum();
        long miss = misses.sum();
        long total = hit + miss;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("hits", hit);
        data.put("misses", miss);
        data.put("stores", stores.sum());
        data.put("failures", failures.sum());
        data.put("hitRate", total == 0 ? 0 : Math.round(hit / (double) total * 1000) / 1000.0);
        return data;
    }

    /** 仅缓存「有依据且引用可回溯」的答案；拒答与寒暄没有 chunkKey，自然被排除 */
    public static boolean isCacheable(RagAnswer answer) {
        if (answer == null || !answer.grounded()) {
            return false;
        }
        List<Map<String, Object>> citations = answer.citations();
        if (citations == null || citations.isEmpty()) {
            return false;
        }
        for (Map<String, Object> citation : citations) {
            if (citation != null && !text(citation.get("chunkKey")).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 归一化：去掉所有非字母数字字符并转小写，与 {@link RagQueryPlanner#normalize} 同口径，
     * 使「漏服了怎么办」「漏服了怎么办？」落在同一个键上。
     */
    public static String normalize(String question) {
        return RagQueryPlanner.normalize(question);
    }

    /**
     * 精确键：{@code ylysh:rag:sem:SHA-256(normalize|elderScope|knowledgeVersion)}。
     *
     * @return 摘要算法不可用时返回 null，调用方据此跳过缓存（降级）
     */
    public String key(String normalized, Long elderId, String knowledgeVersion) {
        if (normalized == null) {
            return null;
        }
        String scope = elderId == null ? "-" : String.valueOf(elderId);
        String version = (knowledgeVersion == null || knowledgeVersion.isBlank())
                ? "v0" : knowledgeVersion.trim();
        String digest = sha256Hex(normalized + "|" + scope + "|" + version);
        return digest == null ? null : KEY_PREFIX + digest;
    }

    /** 按摘要稳定分桶做灰度：同一归一化问题永远落同一桶，读与写判定一致 */
    public boolean inGrayScope(String normalized, int grayPercent) {
        if (grayPercent <= 0) {
            return false;
        }
        if (grayPercent >= 100) {
            return true;
        }
        String digest = sha256Hex(normalized);
        if (digest == null) {
            return false;
        }
        long bucket = Long.parseUnsignedLong(digest.substring(0, 8), 16) % 100;
        return bucket < grayPercent;
    }

    private static long elapsedMs(long start) {
        return Math.max(System.currentTimeMillis() - start, 0);
    }

    private String sha256Hex(String raw) {
        try {
            MessageDigest digest = digestSupplier.get();
            byte[] bytes = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            log.warn("SHA-256 不可用，语义缓存本次降级为不启用：{}", e.getMessage());
            return null;
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static RagAnswer markCached(RagAnswer answer) {
        Map<String, Object> retrieval = new LinkedHashMap<>(answer.retrieval());
        retrieval.put("cacheHit", Boolean.TRUE);
        return new RagAnswer(answer.answer(), answer.tier(), answer.fromLlm(), answer.grounded(),
                answer.latencyMs(), answer.citations(), answer.chunks(), answer.entities(),
                answer.relations(), answer.paths(), retrieval);
    }

    /** 由注入配置组装策略；包级可见便于测试覆写，生产走同一入口保证口径一致 */
    Policy policy() {
        return new Policy(enabled, ttlSeconds, grayPercent, similarityThreshold, knowledgeVersion);
    }

    /**
     * 近似级扩展点（P1 未启用）：后续接入 embedding 近邻召回后覆写此方法，
     * 按 {@link Policy#similarityThreshold()} 返回同知识域的历史答案。默认返回空。
     */
    protected Optional<RagAnswer> lookupNeighbor(String normalized, Long elderId, Policy policy,
                                                 long start) {
        if (policy.similarityThreshold() >= 1.0) {
            return Optional.empty();
        }
        return Optional.empty();
    }

    /**
     * 摘要算法提供者：默认 SHA-256；抽出来是为了能在测试里注入失败场景，
     * 验证「算法缺失即降级」而不是抛错拖垮主链路。
     */
    @FunctionalInterface
    public interface MessageDigestSupplier {
        MessageDigest get() throws NoSuchAlgorithmException;
    }

    /** 缓存策略参数对象：不可变，数值在构造时收敛到安全区间 */
    public record Policy(boolean enabled, int ttlSeconds, int grayPercent,
                         double similarityThreshold, String knowledgeVersion) {

        public Policy {
            ttlSeconds = Math.max(ttlSeconds, 0);
            grayPercent = Math.min(100, Math.max(grayPercent, 0));
            similarityThreshold = Math.min(1.0, Math.max(similarityThreshold, 0.0));
            knowledgeVersion = (knowledgeVersion == null || knowledgeVersion.isBlank())
                    ? "v0" : knowledgeVersion.trim();
        }
    }

    /** 缓存值快照：字段与 {@link RagAnswer} 对齐，保证命中能原样重建 */
    public record CachedAnswer(String answer, String tier, boolean fromLlm, boolean grounded,
                               long latencyMs, List<Map<String, Object>> citations, int chunks,
                               List<String> entities, List<Map<String, Object>> relations,
                               List<Map<String, Object>> paths, Map<String, Object> retrieval) {

        static CachedAnswer from(RagAnswer source) {
            return new CachedAnswer(source.answer(), source.tier(), source.fromLlm(),
                    source.grounded(), source.latencyMs(), copyOf(source.citations()),
                    source.chunks(), copyOf(source.entities()), copyOf(source.relations()),
                    copyOf(source.paths()), copyOf(source.retrieval()));
        }

        RagAnswer toAnswer(long latencyMs) {
            return new RagAnswer(answer(), tier(), fromLlm(), grounded(), latencyMs,
                    citations(), chunks(), entities(), relations(), paths(), retrieval());
        }

        private static <T> List<T> copyOf(List<T> source) {
            return source == null ? List.of() : new ArrayList<>(source);
        }

        private static Map<String, Object> copyOf(Map<String, Object> source) {
            return new LinkedHashMap<>(source);
        }
    }
}
