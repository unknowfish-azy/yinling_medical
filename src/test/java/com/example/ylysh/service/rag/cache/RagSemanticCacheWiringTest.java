package com.example.ylysh.service.rag.cache;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.common.SharedStateService;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import com.example.ylysh.service.rag.KnowledgeVectorStore;
import com.example.ylysh.service.rag.RagAnswerService;
import com.example.ylysh.service.rag.RagAnswerService.RagAnswer;
import com.example.ylysh.service.rag.RagMetrics;
import com.example.ylysh.service.rag.RagQueryPlanner;
import com.example.ylysh.service.rag.RagRetrievalValidator;
import com.example.ylysh.service.rag.RagTraceStore;
import com.example.ylysh.service.rag.cache.RagSemanticCache.Policy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 接入回归：语义缓存关闭时行为与升级前一致（同问题仍走两次生成），
 * 开启并灰度 100% 时第二次命中缓存、不再调用大模型。
 */
class RagSemanticCacheWiringTest {

    private CareKnowledgeService knowledge;
    private LlmClientService llmClient;
    private AgentReasoningVerifier verifier;
    private RagMetrics metrics;
    private FakeState state;

    @BeforeEach
    void setUp() {
        knowledge = mock(CareKnowledgeService.class);
        llmClient = mock(LlmClientService.class);
        verifier = mock(AgentReasoningVerifier.class);
        metrics = new RagMetrics();
        state = new FakeState();

        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), isNull(),
                anyBoolean())).thenReturn(List.of(hit()));
        when(llmClient.embeddingAvailable()).thenReturn(false);
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble()))
                .thenReturn(new LlmClientService.ChatResult("翻身前先确认鼻胃管固定、无牵拉。",
                        List.of(), 0, 0, 120, "stop", null));
        when(verifier.verify(anyString(), anyList(), anyString(), isNull(), isNull()))
                .thenReturn(new AgentReasoningVerifier.Verdict(true, List.of(), null));
    }

    private RagAnswerService service(RagSemanticCache cache) {
        return new RagAnswerService(knowledge, llmClient, mock(KnowledgeVectorStore.class),
                verifier, metrics, GraphRetriever.disabled(), RagQueryPlanner.disabled(),
                RagRetrievalValidator.disabled(), RagTraceStore.noop(), null,
                null, null, null, cache);
    }

    private RagSemanticCache cache(Policy policy) {
        return new RagSemanticCache(state) {
            @Override
            Policy policy() {
                return policy;
            }
        };
    }

    @Test
    @DisplayName("开关关闭时同一问题仍完整走链路，不改变既有行为")
    void disabledKeepsLegacyBehavior() {
        RagAnswerService service = service(cache(new Policy(false, 300, 100, 0.95, "v1")));

        RagAnswer first = service.answer("鼻胃管要怎么固定", null, null);
        RagAnswer second = service.answer("鼻胃管要怎么固定", null, null);

        assertFalse(first.retrieval().containsKey("cacheHit"));
        assertFalse(second.retrieval().containsKey("cacheHit"));
        verify(llmClient, times(2)).chat(anyList(), anyList(), anyDouble());
    }

    @Test
    @DisplayName("开启后第二次相同问题命中缓存，跳过检索与生成")
    void enabledCacheHitsOnSecondCall() {
        RagAnswerService service = service(cache(new Policy(true, 300, 100, 0.95, "v1")));

        RagAnswer first = service.answer("鼻胃管要怎么固定", null, null);
        RagAnswer second = service.answer("鼻胃管要怎么固定", null, null);

        assertTrue(first.grounded());
        assertEquals(Boolean.TRUE, second.retrieval().get("cacheHit"));
        assertEquals(first.answer(), second.answer());
        assertEquals(first.citations(), second.citations());
        verify(llmClient, times(1)).chat(anyList(), anyList(), anyDouble());
        assertEquals(2L, metrics.snapshot().get("answers"));
    }

    private static Map<String, Object> hit() {
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", "鼻胃管固定与更换");
        hit.put("content", "翻身前确认鼻胃管固定、无牵拉。");
        hit.put("score", 90);
        hit.put("semantic", 80);
        hit.put("category", "管路护理");
        hit.put("source", "《鼻胃管居家护理技术操作共识》");
        hit.put("issuer", "省护理学会");
        hit.put("reviewedAt", "2026-11-05");
        hit.put("evidenceLevel", "A");
        hit.put("tags", List.of("鼻饲"));
        hit.put("stale", false);
        hit.put("exact", true);
        hit.put("chunkKey", "chunk-1");
        return hit;
    }

    /** 最小内存共享状态：只实现 put/get/delete，足够验证接线 */
    private static final class FakeState implements SharedStateService {

        private final Map<String, String> data = new ConcurrentHashMap<>();

        @Override
        public boolean tryAcquire(String key, int limit, long windowMillis) {
            return true;
        }

        @Override
        public void put(String key, String value, long ttlMillis) {
            data.put(key, value);
        }

        @Override
        public String get(String key) {
            return data.get(key);
        }

        @Override
        public boolean delete(String key) {
            return data.remove(key) != null;
        }

        @Override
        public int size() {
            return data.size();
        }
    }
}
