package com.example.ylysh.service.rag.cache;

import com.example.ylysh.common.SharedStateService;
import com.example.ylysh.service.rag.RagAnswerService.RagAnswer;
import com.example.ylysh.service.rag.cache.RagSemanticCache.CachedAnswer;
import com.example.ylysh.service.rag.cache.RagSemanticCache.Policy;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 语义缓存单测：正常命中、边界（TTL/灰度/开关/版本）、异常（后端故障/序列化损坏/摘要缺失）。
 */
class RagSemanticCacheTest {

    private static final Policy ALL = new Policy(true, 300, 100, 0.95, "v1");

    private FakeState state;
    private ObjectMapper mapper;
    private RagSemanticCache cache;

    @BeforeEach
    void setUp() {
        state = new FakeState();
        mapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        cache = new RagSemanticCache(state, mapper, () -> MessageDigest.getInstance("SHA-256"));
    }

    // ---------------------------------------------------------------- 正常流程

    @Test
    @DisplayName("写入后按归一化问题命中，完整重建答案并标注 cacheHit")
    void storeThenLookupRebuildsFullAnswer() {
        RagAnswer source = fullAnswer();
        cache.store("  漏服了怎么办？ ", null, source, ALL);

        Optional<RagAnswer> hit = cache.lookup("漏服了怎么办", null, ALL);

        assertTrue(hit.isPresent());
        RagAnswer got = hit.get();
        assertEquals("漏服一次的处理", got.answer());
        assertEquals("precise", got.tier());
        assertTrue(got.fromLlm());
        assertTrue(got.grounded());
        assertEquals(1, got.chunks());
        assertEquals(List.of("氨氯地平"), got.entities());
        assertEquals("ck-1", got.citations().get(0).get("chunkKey"));
        assertEquals("A->B", got.paths().get(0).get("path"));
        assertEquals("RETRIEVE", got.retrieval().get("decision"));
        assertEquals(Boolean.TRUE, got.retrieval().get("cacheHit"));
        assertTrue(got.latencyMs() >= 0);
        assertEquals(1L, cache.stats().get("hits"));
        assertEquals(1L, cache.stats().get("stores"));
        assertEquals(1.0, cache.stats().get("hitRate"));
    }

    @Test
    @DisplayName("问题 elderId 不同则不复用：同一句话对不同老人答案可能不同")
    void elderScopeIsolatesEntries() {
        cache.store("漏服了怎么办", 1L, fullAnswer(), ALL);

        assertTrue(cache.lookup("漏服了怎么办", 1L, ALL).isPresent());
        assertTrue(cache.lookup("漏服了怎么办", 2L, ALL).isEmpty());
        assertEquals(1L, cache.stats().get("misses"));
    }

    @Test
    @DisplayName("知识版本变更后旧条目自然失效")
    void knowledgeVersionInvalidatesOldEntry() {
        cache.store("漏服了怎么办", null, fullAnswer(),
                new Policy(true, 300, 100, 0.95, "v1"));

        assertTrue(cache.lookup("漏服了怎么办", null,
                new Policy(true, 300, 100, 0.95, "v2")).isEmpty());
        assertTrue(cache.lookup("漏服了怎么办", null,
                new Policy(true, 300, 100, 0.95, "v1")).isPresent());
    }

    @Test
    @DisplayName("delete 精确删除某条缓存")
    void deleteRemovesOnlyTargetEntry() {
        cache.store("漏服了怎么办", 1L, fullAnswer(), ALL);
        cache.store("鼻胃管怎么固定", 1L, fullAnswer(), ALL);

        assertTrue(cache.delete("漏服了怎么办", 1L, ALL));
        assertFalse(cache.delete("漏服了怎么办", 1L, ALL));
        assertTrue(cache.lookup("鼻胃管怎么固定", 1L, ALL).isPresent());
    }

    @Test
    @DisplayName("统计计数准确：命中、未命中、失败分别累计")
    void statsAccumulateCounts() {
        cache.store("漏服了怎么办", null, fullAnswer(), ALL);
        cache.lookup("漏服了怎么办", null, ALL);
        cache.lookup("另一个问题", null, ALL);

        Map<String, Object> stats = cache.stats();
        assertEquals(1L, stats.get("hits"));
        assertEquals(1L, stats.get("misses"));
        assertEquals(0L, stats.get("failures"));
        assertEquals(0.5, stats.get("hitRate"));
    }

    // ---------------------------------------------------------------- 只缓存安全答案

    @Test
    @DisplayName("只有 grounded 且引用带 chunkKey 的答案才入缓存")
    void onlyGroundedSourcedAnswersAreCached() {
        assertTrue(RagSemanticCache.isCacheable(fullAnswer()));
        assertFalse(RagSemanticCache.isCacheable(null));
        assertFalse(RagSemanticCache.isCacheable(
                answerWithCitation(false, "ck-1")));
        assertFalse(RagSemanticCache.isCacheable(
                answerWithCitation(true, " ")));
        assertFalse(RagSemanticCache.isCacheable(
                new RagAnswer("拒答", "unknown", false, true, 1, List.of(), 0,
                        List.of(), List.of(), List.of(), Map.of())));
        RagAnswer nullCitations = new RagAnswer("x", "precise", true, true, 1, null, 1,
                List.of(), List.of(), List.of(), Map.of());
        assertFalse(RagSemanticCache.isCacheable(nullCitations));
        List<Map<String, Object>> irregular = new ArrayList<>();
        irregular.add(null);
        irregular.add(new LinkedHashMap<>());
        assertFalse(RagSemanticCache.isCacheable(
                new RagAnswer("x", "precise", true, true, 1, irregular, 1,
                        List.of(), List.of(), List.of(), Map.of())));

        cache.store("未溯源问题", null, answerWithCitation(true, ""), ALL);
        cache.store("拒答问题", null, nullCitations, ALL);
        assertEquals(0L, cache.stats().get("stores"));
        assertEquals(0, state.size());
    }

    @Test
    @DisplayName("空列表与 null 字段的快照在序列化时不丢字段")
    void snapshotHandlesNullCollections() {
        CachedAnswer snapshot = CachedAnswer.from(new RagAnswer("a", "t", false, true, 7,
                null, 0, null, null, null, null));
        assertEquals(7L, snapshot.latencyMs());
        assertEquals("a", snapshot.answer());
        assertEquals("t", snapshot.tier());
        assertFalse(snapshot.fromLlm());
        assertTrue(snapshot.grounded());
        assertEquals(0, snapshot.chunks());
        assertNotNull(snapshot.citations());
        assertNotNull(snapshot.entities());
        assertNotNull(snapshot.relations());
        assertNotNull(snapshot.paths());
        assertNotNull(snapshot.retrieval());

        RagAnswer rebuilt = snapshot.toAnswer(3);
        assertEquals(List.of(), rebuilt.citations());
        assertEquals(List.of(), rebuilt.entities());
        assertEquals(Map.of(), rebuilt.retrieval());
    }

    // ---------------------------------------------------------------- 键与归一化

    @Test
    @DisplayName("归一化忽略标点、空白与大小写，同义问法落在同一键")
    void normalizationUnifiesEquivalentQuestions() {
        assertEquals(RagSemanticCache.normalize(" 漏服了怎么办？ "),
                RagSemanticCache.normalize("漏服了怎么办"));
        assertEquals(RagSemanticCache.normalize("ABC-123"), "abc123");
        assertEquals(RagSemanticCache.normalize(null), "");

        String key1 = cache.key("漏服了怎么办", null, "v1");
        String key2 = cache.key(RagSemanticCache.normalize(" 漏服了怎么办？ "), null, "v1");
        assertEquals(key1, key2);
        assertTrue(key1.startsWith("ylysh:rag:sem:"));
    }

    @Test
    @DisplayName("elderId 为空与知识版本为空分别落到安全默认值")
    void keyFallbacksForNullScopeAndVersion() {
        assertEquals(cache.key("q", null, "v0"), cache.key("q", null, null));
        assertEquals(cache.key("q", null, "v0"), cache.key("q", null, "  "));
        assertEquals(cache.key("q", 7L, "v0"), cache.key("q", 7L, null));
        assertNull(cache.key(null, null, "v0"));
    }

    @Test
    @DisplayName("Policy 把越界数值收敛到安全区间")
    void policyClampsOutOfRangeValues() {
        Policy policy = new Policy(false, -10, 150, 1.8, "  ");
        assertFalse(policy.enabled());
        assertEquals(0, policy.ttlSeconds());
        assertEquals(100, policy.grayPercent());
        assertEquals(1.0, policy.similarityThreshold());
        assertEquals("v0", policy.knowledgeVersion());
    }

    // ---------------------------------------------------------------- 开关与灰度

    @Test
    @DisplayName("关闭或 TTL 非正时既不读也不写，行为与接入前一致")
    void disabledOrZeroTtlSkipsCache() {
        Policy disabled = new Policy(false, 300, 100, 0.95, "v1");
        cache.store("漏服了怎么办", null, fullAnswer(), disabled);
        assertTrue(cache.lookup("漏服了怎么办", null, disabled).isEmpty());
        assertEquals(0, state.size());

        Policy zeroTtl = new Policy(true, 0, 100, 0.95, "v1");
        cache.store("漏服了怎么办", null, fullAnswer(), zeroTtl);
        assertTrue(cache.lookup("漏服了怎么办", null, zeroTtl).isEmpty());
        assertEquals(0, state.size());
    }

    @Test
    @DisplayName("共享状态后端为空时整层降级为直通")
    void nullBackendDegradesCleanly() {
        RagSemanticCache noState = new RagSemanticCache(null, mapper,
                () -> MessageDigest.getInstance("SHA-256"));
        assertTrue(noState.lookup("q", null, ALL).isEmpty());
        noState.store("q", null, fullAnswer(), ALL);
        assertFalse(noState.delete("q", null));
        assertEquals(0L, noState.stats().get("hits"));
    }

    @Test
    @DisplayName("灰度按比例稳定分流：同一问题读与写判定一致")
    void grayReleaseSplitsStably() {
        Policy tenPercent = new Policy(true, 300, 10, 0.95, "v1");
        String inScope = null;
        String outScope = null;
        for (int i = 0; i < 2000 && (inScope == null || outScope == null); i++) {
            String q = "问题" + i;
            if (cache.inGrayScope(q, 10)) {
                inScope = q;
            } else {
                outScope = q;
            }
        }
        assertNotNull(inScope);
        assertNotNull(outScope);

        cache.store(inScope, null, fullAnswer(), tenPercent);
        cache.store(outScope, null, fullAnswer(), tenPercent);
        assertEquals(1, state.size());
        assertTrue(cache.lookup(inScope, null, tenPercent).isPresent());
        assertTrue(cache.lookup(outScope, null, tenPercent).isEmpty());

        assertFalse(cache.inGrayScope("任意问题", 0));
        assertTrue(cache.inGrayScope("任意问题", 100));
    }

    @Test
    @DisplayName("近似级扩展点在阈值 1.0 时直接跳过，阈值<1.0 时仍为未命中")
    void approximateLevelIsReservedNoop() {
        assertTrue(cache.lookup("没有缓存的问题", null,
                new Policy(true, 300, 100, 1.0, "v1")).isEmpty());
        assertTrue(cache.lookup("没有缓存的问题", null, ALL).isEmpty());
    }

    // ---------------------------------------------------------------- 边界：过期与损坏

    @Test
    @DisplayName("条目超过 TTL 后视为未命中，不再返回旧答案")
    void expiredEntryIsNotServed() throws Exception {
        cache.store("漏服了怎么办", null, fullAnswer(), ALL);
        state.skew = 400_000L;

        assertTrue(cache.lookup("漏服了怎么办", null, ALL).isEmpty());
        assertEquals(1L, cache.stats().get("misses"));
    }

    @Test
    @DisplayName("缺少格式前缀的值直接丢弃并清理，避免跨版本误用")
    void valueWithoutPrefixIsDiscarded() {
        String key = cache.key(cache.normalize("漏服了怎么办"), null, "v1");
        state.put(key, "{\"answer\":\"旧数据\"}", 10_000L);

        assertTrue(cache.lookup("漏服了怎么办", null, ALL).isEmpty());
        assertNull(state.get(key));
        assertEquals(1L, cache.stats().get("misses"));
    }

    @Test
    @DisplayName("反序列化失败时丢弃该条目并按未命中处理")
    void corruptValueIsDiscarded() {
        String key = cache.key(cache.normalize("漏服了怎么办"), null, "v1");
        state.put(key, "v1:{不是合法json", 10_000L);

        assertTrue(cache.lookup("漏服了怎么办", null, ALL).isEmpty());
        assertNull(state.get(key));
        assertEquals(1L, cache.stats().get("failures"));
        assertEquals(1L, cache.stats().get("misses"));
    }

    // ---------------------------------------------------------------- 异常：降级不阻塞

    @Test
    @DisplayName("SHA-256 不可用时摘要退化为空，读写整体跳过而非抛错")
    void missingDigestDegradesInsteadOfThrowing() {
        RagSemanticCache broken = new RagSemanticCache(state, mapper,
                () -> { throw new NoSuchAlgorithmException("no sha"); });

        assertNull(broken.key("q", null, "v1"));
        assertFalse(broken.inGrayScope("q", 50));
        assertFalse(broken.delete("漏服了怎么办", null, ALL));
        assertTrue(broken.lookup("漏服了怎么办", null, ALL).isEmpty());
        broken.store("漏服了怎么办", null, fullAnswer(), ALL);

        assertEquals(0, state.size());
        assertEquals(0L, broken.stats().get("stores"));
    }

    @Test
    @DisplayName("后端读取抛异常时按未命中处理，不影响主链路")
    void backendReadFailureIsTreatedAsMiss() {
        state.failGet = true;
        assertTrue(cache.lookup("漏服了怎么办", null, ALL).isEmpty());
        assertEquals(1L, cache.stats().get("misses"));
        assertEquals(1L, cache.stats().get("failures"));
    }

    @Test
    @DisplayName("后端写入抛异常时只记失败，不向上冒泡")
    void backendWriteFailureDoesNotPropagate() {
        state.failPut = true;
        cache.store("漏服了怎么办", null, fullAnswer(), ALL);
        assertEquals(1L, cache.stats().get("failures"));
        assertEquals(0L, cache.stats().get("stores"));
    }

    @Test
    @DisplayName("序列化失败时按未缓存处理，主链路照常返回答案")
    void serializationFailureIsSwallowed() throws Exception {
        ObjectMapper bad = mock(ObjectMapper.class);
        when(bad.writeValueAsString(any())).thenThrow(new RuntimeException("boom"));
        RagSemanticCache failing = new RagSemanticCache(state, bad,
                () -> MessageDigest.getInstance("SHA-256"));

        failing.store("漏服了怎么办", null, fullAnswer(), ALL);

        assertEquals(0, state.size());
        assertEquals(1L, failing.stats().get("failures"));
    }

    // ---------------------------------------------------------------- 辅助

    private static RagAnswer fullAnswer() {
        Map<String, Object> citation = new LinkedHashMap<>();
        citation.put("chunkKey", "ck-1");
        citation.put("title", "《居家慢病用药共识》");
        Map<String, Object> relation = new LinkedHashMap<>();
        relation.put("from", "A");
        relation.put("to", "B");
        Map<String, Object> path = new LinkedHashMap<>();
        path.put("path", "A->B");
        Map<String, Object> retrieval = new LinkedHashMap<>();
        retrieval.put("decision", "RETRIEVE");
        retrieval.put("traceId", "t-1");
        return new RagAnswer("漏服一次的处理", "precise", true, true, 88,
                List.of(citation), 1, List.of("氨氯地平"), List.of(relation), List.of(path),
                retrieval);
    }

    private static RagAnswer answerWithCitation(boolean grounded, String chunkKey) {
        Map<String, Object> citation = new LinkedHashMap<>();
        citation.put("chunkKey", chunkKey);
        return new RagAnswer("答案", "precise", true, grounded, 10,
                new ArrayList<>(List.of(citation)), 1, List.of(), List.of(), List.of(), Map.of());
    }

    /** 内存版共享状态：支持 TTL 偏移与故障注入，保证测试确定性 */
    private static final class FakeState implements SharedStateService {

        private final Map<String, String> data = new ConcurrentHashMap<>();
        private final Map<String, Long> expireAt = new ConcurrentHashMap<>();
        private volatile long skew = 0L;
        private volatile boolean failGet = false;
        private volatile boolean failPut = false;

        private long now() {
            return System.currentTimeMillis() + skew;
        }

        @Override
        public boolean tryAcquire(String key, int limit, long windowMillis) {
            return true;
        }

        @Override
        public void put(String key, String value, long ttlMillis) {
            if (failPut) {
                throw new RuntimeException("backend down");
            }
            if (key == null || key.isBlank() || value == null || ttlMillis <= 0) {
                return;
            }
            data.put(key, value);
            expireAt.put(key, now() + ttlMillis);
        }

        @Override
        public String get(String key) {
            if (failGet) {
                throw new RuntimeException("backend down");
            }
            Long expire = expireAt.get(key);
            if (expire != null && expire <= now()) {
                data.remove(key);
                expireAt.remove(key);
                return null;
            }
            return data.get(key);
        }

        @Override
        public boolean delete(String key) {
            expireAt.remove(key);
            return data.remove(key) != null;
        }

        @Override
        public int size() {
            return data.size();
        }
    }
}
