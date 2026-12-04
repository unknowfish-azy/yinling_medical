package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 答复缓存：命中缓存时不仅要复用文本，还要保留证据链，供 SSE evidence 事件上报。
 */
class AgentAnswerCacheTest {

    @Test
    @DisplayName("写入缓存时保存证据链，命中后原样返回")
    void shouldPersistEvidenceWithCachedReply() {
        AgentAnswerCache cache = new AgentAnswerCache(8, 60_000);
        Map<String, Object> evidence = Map.of(
                "tools", List.of(Map.of("name", "knowledge.search", "status", "success")),
                "citations", List.of(Map.of("title", "卒中后吞咽与语言康复")),
                "verification", Map.of("passed", true));

        cache.put("k", "答复", "local", evidence);

        AgentAnswerCache.Cached cached = cache.get("k");
        assertEquals("答复", cached.reply());
        assertEquals(evidence, cached.evidence(), "缓存命中后证据链不能丢");
    }

    @Test
    @DisplayName("旧的三参写入仍然可用，证据默认为空")
    void shouldDefaultEvidenceToEmpty() {
        AgentAnswerCache cache = new AgentAnswerCache(8, 60_000);
        cache.put("k", "答复", "local");

        AgentAnswerCache.Cached cached = cache.get("k");
        assertTrue(cached.evidence().isEmpty());
    }
}