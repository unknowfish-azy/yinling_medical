package com.example.ylysh.service.rag;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.multimodal.MediaChunk;
import com.example.ylysh.service.multimodal.MediaKind;
import com.example.ylysh.service.multimodal.MediaVectorStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 多模态检索接入：媒体召回是<b>追加</b>而非替换。
 * <p>
 * 三条验收线：
 * <ol>
 *   <li>文本 topN 配额不被压缩——媒体是额外召回，不是抢文本的位置；</li>
 *   <li>溯源必须能回答「哪个文件、哪种媒体、哪一段」，所以 mediaKind / fileName / locator 要进 citations；</li>
 *   <li>时间码不能进复核证据——{@code GroundingGuard} 把 hit 的所有 value 拼成证据，
 *       「00:05」里的数字会让数字校验变宽松。</li>
 * </ol>
 */
class RagMultimodalRetrievalTest {

    private CareKnowledgeService knowledge;
    private LlmClientService llmClient;
    private KnowledgeVectorStore vectorStore;
    private AgentReasoningVerifier verifier;
    private MediaVectorStore mediaStore;
    private RagAnswerService service;

    @BeforeEach
    void setUp() {
        knowledge = mock(CareKnowledgeService.class);
        llmClient = mock(LlmClientService.class);
        vectorStore = mock(KnowledgeVectorStore.class);
        verifier = mock(AgentReasoningVerifier.class);
        mediaStore = mock(MediaVectorStore.class);
        service = new RagAnswerService(knowledge, llmClient, vectorStore, verifier, new RagMetrics(),
                mediaStore);

        when(vectorStore.ready()).thenReturn(false);
        when(knowledge.embedQuery(anyString()))
                .thenReturn(new CareKnowledgeService.QueryVectors(new double[]{1, 0}, new double[]{1, 0}));
    }

    private void stubTextHits(int count) {
        List<Map<String, Object>> hits = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Map<String, Object> hit = new LinkedHashMap<>();
            hit.put("title", "文本条目" + i);
            hit.put("content", "术后饮食要清淡易消化，少油腻，多吃蔬菜水果。".repeat(2));
            hit.put("score", 90 - i);
            hit.put("semantic", 80);
            hit.put("category", "用药安全");
            hit.put("source", "《照护指南》");
            hit.put("issuer", "医学会");
            hit.put("reviewedAt", "2026-01-01");
            hit.put("evidenceLevel", "B");
            hit.put("stale", false);
            hit.put("exact", i == 0);
            hit.put("chunkKey", "text-" + i);
            hits.add(hit);
        }
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(),
                anyBoolean())).thenReturn(hits);
    }

    private static MediaVectorStore.ScoredMediaChunk media(String locator, String content, double score) {
        return media("media-9#0", "术后宣教.mp4", locator, content, score);
    }

    private static MediaVectorStore.ScoredMediaChunk media(String key, String fileName, String locator,
                                                           String content, double score) {
        MediaChunk chunk = MediaChunk.of(key, 9L, fileName, MediaKind.VIDEO, locator, content);
        return new MediaVectorStore.ScoredMediaChunk(chunk, score);
    }

    private void stubMedia(MediaVectorStore.ScoredMediaChunk... hits) {
        when(mediaStore.ready()).thenReturn(true);
        when(mediaStore.search(any(double[].class), anyInt())).thenReturn(List.of(hits));
    }

    private void stubLlm(String content) {
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble()))
                .thenReturn(new LlmClientService.ChatResult(content, List.of(), 0, 0, 40, "stop", null));
        when(verifier.verify(anyString(), anyList(), anyString(), isNull(), isNull()))
                .thenReturn(new AgentReasoningVerifier.Verdict(true, List.of(), null));
    }

    @Test
    @DisplayName("文本 topN 不被压缩：媒体是追加召回，文本命中一条不少")
    void textQuotaIsNotCompressedByMedia() {
        stubTextHits(6);
        stubMedia(media("00:05 画面", "术后饮食要清淡易消化。", 0.82));
        stubLlm("术后饮食要清淡易消化。");

        RagAnswerService.RagAnswer answer = service.answer("术后饮食要注意什么", null, null);

        assertEquals(5, answer.chunks(), "文本 topN=4 条 + 媒体 1 条");
        long textCount = answer.citations().stream()
                .filter(c -> !Boolean.TRUE.equals(c.get("fromMedia"))).count();
        assertEquals(4, textCount, "文本命中必须保持 topN 条");
        verify(mediaStore).search(any(double[].class), anyInt());
    }

    @Test
    @DisplayName("媒体命中进入 citations：带媒体类型、文件名与定位，可溯源到具体时间点")
    void mediaHitCarriesProvenanceInCitations() {
        stubTextHits(1);
        stubMedia(media("00:05 画面", "术后饮食要清淡易消化。", 0.82));
        stubLlm("术后饮食要清淡易消化。");

        RagAnswerService.RagAnswer answer = service.answer("术后饮食要注意什么", null, null);

        Map<String, Object> citation = answer.citations().stream()
                .filter(c -> Boolean.TRUE.equals(c.get("fromMedia")))
                .findFirst()
                .orElseThrow();

        assertEquals("术后宣教.mp4", citation.get("title"));
        assertEquals("VIDEO", citation.get("mediaKind"));
        assertEquals("视频", citation.get("mediaLabel"));
        assertEquals(Long.valueOf(9L), citation.get("assetId"));
        assertEquals("术后宣教.mp4", citation.get("fileName"));
        assertEquals("00:05 画面", citation.get("locator"));
        assertEquals("media-9#0", citation.get("chunkKey"));
    }

    @Test
    @DisplayName("参考来源渲染：媒体条目格式与文献来源区分")
    void mediaCitationRendersDistinctly() {
        stubTextHits(1);
        stubMedia(media("00:05 画面", "术后饮食要清淡易消化。", 0.82));
        stubLlm("术后饮食要清淡易消化。");

        RagAnswerService.RagAnswer answer = service.answer("术后饮食要注意什么", null, null);

        assertTrue(answer.answer().contains("《术后宣教.mp4》（视频 · 00:05 画面）。"), answer.answer());
        assertTrue(answer.answer().contains("《文本条目0》，"), answer.answer());
    }

    @Test
    @DisplayName("媒体条目进入提示词：标明媒体类型、文件与定位，让模型知道这是素材而非指南")
    void mediaHitEntersPromptContext() {
        stubTextHits(1);
        stubMedia(media("00:05 画面", "术后饮食要清淡易消化。", 0.82));
        stubLlm("术后饮食要清淡易消化。");

        service.answer("术后饮食要注意什么", null, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(llmClient).chat(captor.capture(), anyList(), anyDouble());
        String user = String.valueOf(captor.getValue().get(1).get("content"));

        assertTrue(user.contains("媒体类型：视频"), user);
        assertTrue(user.contains("文件：术后宣教.mp4"), user);
        assertTrue(user.contains("定位：00:05 画面"), user);
        assertTrue(user.contains("术后饮食要清淡易消化。"), user);
    }

    @Test
    @DisplayName("复核证据剥离时间码：locator 与 assetId 不进 verifier，文本命中原样不动")
    void locatorIsStrippedFromVerifierEvidence() {
        stubTextHits(1);
        stubMedia(media("00:05 画面", "术后饮食要清淡易消化。", 0.82));
        stubLlm("术后饮食要清淡易消化。");

        service.answer("术后饮食要注意什么", null, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(verifier).verify(anyString(), captor.capture(), anyString(), isNull(), isNull());
        List<Map<String, Object>> evidence = captor.getValue();

        Map<String, Object> mediaEvidence = evidence.stream()
                .filter(h -> Boolean.TRUE.equals(h.get("fromMedia")))
                .findFirst()
                .orElseThrow();
        assertNull(mediaEvidence.get("locator"), "时间码里的数字会让数字校验变宽松");
        assertNull(mediaEvidence.get("assetId"));
        assertEquals("术后宣教.mp4", mediaEvidence.get("fileName"), "文件名仍保留，证据不能被剥空");

        Map<String, Object> textEvidence = evidence.stream()
                .filter(h -> !Boolean.TRUE.equals(h.get("fromMedia")))
                .findFirst()
                .orElseThrow();
        assertEquals("《照护指南》", textEvidence.get("source"), "文本命中原样不动");
    }

    @Test
    @DisplayName("低分媒体不进入上下文：媒体噪声代价更高，阈值比文本更严")
    void lowScoreMediaIsFilteredOut() {
        stubTextHits(1);
        stubMedia(media("00:05 画面", "无关内容", 0.20));
        stubLlm("术后饮食要清淡易消化。");

        RagAnswerService.RagAnswer answer = service.answer("术后饮食要注意什么", null, null);

        assertEquals(1, answer.chunks());
        assertTrue(answer.citations().stream().noneMatch(c -> Boolean.TRUE.equals(c.get("fromMedia"))));
    }

    @Test
    @DisplayName("媒体库未就绪：完全等价于关闭，文本问答逐字不变")
    void unreadyMediaStoreIsIgnored() {
        stubTextHits(2);
        when(mediaStore.ready()).thenReturn(false);
        stubLlm("术后饮食要清淡易消化。");

        RagAnswerService.RagAnswer answer = service.answer("术后饮食要注意什么", null, null);

        assertEquals(2, answer.chunks());
        verify(mediaStore, never()).search(any(double[].class), anyInt());
    }

    @Test
    @DisplayName("媒体库抛异常：降级为纯文本召回，不能拖垮问答")
    void mediaFailureFallsBackToTextOnly() {
        stubTextHits(2);
        when(mediaStore.ready()).thenReturn(true);
        when(mediaStore.search(any(double[].class), anyInt()))
                .thenThrow(new IllegalStateException("向量库连接中断"));
        stubLlm("术后饮食要清淡易消化。");

        RagAnswerService.RagAnswer answer = service.answer("术后饮食要注意什么", null, null);

        assertEquals(2, answer.chunks());
        assertTrue(answer.citations().stream().noneMatch(c -> Boolean.TRUE.equals(c.get("fromMedia"))));
    }

    @Test
    @DisplayName("嵌入不可用时不做媒体召回：没有查询向量就没有可比对的语义")
    void mediaIsSkippedWithoutQueryVector() {
        stubTextHits(2);
        when(knowledge.embedQuery(anyString())).thenReturn(null);
        stubMedia(media("00:05 画面", "术后饮食要清淡易消化。", 0.82));
        stubLlm("术后饮食要清淡易消化。");

        RagAnswerService.RagAnswer answer = service.answer("术后饮食要注意什么", null, null);

        assertEquals(2, answer.chunks());
        verify(mediaStore, never()).search(any(double[].class), anyInt());
    }

    @Test
    @DisplayName("只有媒体命中：模型不可用时兜底文案标明是素材而非知识库条目")
    void mediaOnlyAnswerUsesMediaWording() {
        stubTextHits(0);
        stubMedia(media("00:05 画面", "术后饮食要清淡易消化，少油腻。", 0.82));
        when(llmClient.isAvailable()).thenReturn(false);

        RagAnswerService.RagAnswer answer = service.answer("术后饮食要注意什么", null, null);

        assertTrue(answer.answer().contains("媒体素材《术后宣教.mp4》提到："), answer.answer());
        assertFalse(answer.fromLlm());
        assertEquals(1, answer.chunks());
    }

    @Test
    @DisplayName("兼容构造（不注入媒体库）：行为与升级前完全一致")
    void legacyConstructorKeepsTextOnlyBehaviour() {
        RagAnswerService legacy = new RagAnswerService(knowledge, llmClient, vectorStore, verifier,
                new RagMetrics());
        stubTextHits(3);
        stubLlm("术后饮食要清淡易消化。");

        RagAnswerService.RagAnswer answer = legacy.answer("术后饮食要注意什么", null, null);

        assertEquals(3, answer.chunks());
        assertTrue(answer.citations().stream().noneMatch(c -> Boolean.TRUE.equals(c.get("fromMedia"))));
        verify(mediaStore, never()).ready();
    }

    @Test
    @DisplayName("媒体命中不被文本去重吞掉：不同文件的切片各自保留，溯源不能丢")
    void mediaHitsFromDifferentFilesAreKept() {
        stubTextHits(1);
        stubMedia(media("media-9#0", "术后宣教.mp4", "00:05 画面", "术后饮食要清淡易消化。", 0.82),
                media("media-10#0", "换药演示.mp4", "00:10 画面", "伤口保持清洁干燥。", 0.71));
        stubLlm("术后饮食要清淡易消化。");

        RagAnswerService.RagAnswer answer = service.answer("术后饮食要注意什么", null, null);

        assertEquals(3, answer.chunks(), "1 条文本 + 2 条媒体");
        long mediaCount = answer.citations().stream()
                .filter(c -> Boolean.TRUE.equals(c.get("fromMedia"))).count();
        assertEquals(2, mediaCount);
        assertTrue(answer.answer().contains("《换药演示.mp4》（视频 · 00:10 画面）。"), answer.answer());
    }

    @Test
    @DisplayName("文本命中列表本身不被改写：追加媒体不破坏原有 hit 对象")
    void textHitsAreNotMutatedByMediaAppend() {
        Map<String, Object> textHit = new LinkedHashMap<>();
        textHit.put("title", "文本条目0");
        textHit.put("content", "术后饮食要清淡易消化，少油腻。".repeat(2));
        textHit.put("score", 90);
        textHit.put("semantic", 80);
        textHit.put("category", "用药安全");
        textHit.put("source", "《照护指南》");
        textHit.put("issuer", "医学会");
        textHit.put("reviewedAt", "2026-01-01");
        textHit.put("evidenceLevel", "B");
        textHit.put("stale", false);
        textHit.put("exact", true);
        textHit.put("chunkKey", "text-0");
        when(knowledge.search(anyString(), anyInt(), anyString(), isNull(), isNull(), any(),
                anyBoolean())).thenReturn(List.of(textHit));
        stubMedia(media("00:05 画面", "术后饮食要清淡易消化。", 0.82));
        stubLlm("术后饮食要清淡易消化。");

        service.answer("术后饮食要注意什么", null, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Map<String, Object>>> verifyCaptor = ArgumentCaptor.forClass(List.class);
        verify(verifier).verify(anyString(), verifyCaptor.capture(), anyString(), isNull(), isNull());
        Map<String, Object> evidence = verifyCaptor.getValue().stream()
                .filter(h -> !Boolean.TRUE.equals(h.get("fromMedia")))
                .findFirst()
                .orElseThrow();

        assertSame(textHit, evidence, "文本命中应原样传给复核器，不复制不改写");
        assertFalse(textHit.containsKey("fromMedia"), "文本 hit 不能被媒体字段污染");
    }
}
