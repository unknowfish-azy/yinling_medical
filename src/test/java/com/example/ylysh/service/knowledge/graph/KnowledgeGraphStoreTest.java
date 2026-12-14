package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 图存储的增量构建口径：文档/抽取器/词表均未变时跳过重建、内容变更只重抽该切片、
 * 条目移除清边、库表异常降级为空图。
 * <p>
 * 用 {@link JdbcTemplate} 子类 + 内存假表替代真实 MySQL：SQL 语句仍走生产代码，
 * 避免 mock 可变参数重载时匹配不到方法导致的假失败。
 */
class KnowledgeGraphStoreTest {

    private CareKnowledgeService knowledge;
    private LlmGraphEnricher enricher;
    private FakeJdbc jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new FakeJdbc();
        knowledge = mock(CareKnowledgeService.class);
        enricher = mock(LlmGraphEnricher.class);
        when(knowledge.lexiconSnapshot()).thenReturn(KnowledgeLexicon.defaults());
        when(enricher.available()).thenReturn(false);
    }

    private KnowledgeGraphStore newStore() {
        return new KnowledgeGraphStore(jdbc, new ObjectMapper(), knowledge, enricher);
    }

    private static KnowledgeChunk chunk(String title, String content) {
        return new KnowledgeChunk(title, title, content, "用药安全", "《指南》", "医学会",
                "2026-01-01", List.of("出血", "抗凝"), "B");
    }

    /** 打开增强并置为全量档位：默认 gray-percent=0 不会触发任何模型调用 */
    private static void enableEnrich(KnowledgeGraphStore store) {
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enrichGrayPercent", 100);
    }

    @Test
    @DisplayName("增量重建：文档、抽取器与词表都未变时直接跳过，返回 reused=true")
    void rebuildSkipsWhenNothingChanged() {
        KnowledgeGraphStore store = newStore();
        List<KnowledgeChunk> chunks = List.of(
                chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。"),
                chunk("阿司匹林与胃出血", "阿司匹林可能引起黑便，出现黑便要停药就医。"));

        KnowledgeGraphStore.BuildReport first = store.rebuild(chunks);
        KnowledgeGraphStore.BuildReport second = store.rebuild(chunks);

        assertFalse(first.reused());
        assertTrue(first.nodes() > 0, "首次构建应有节点：" + first.message());
        assertTrue(second.reused(), "三者未变时应跳过重建：" + second.message());
        assertEquals(0, second.extractedChunks());
        assertTrue(store.ready());
    }

    @Test
    @DisplayName("内容变更：只重抽变更切片，未变切片复用旧边")
    void changedChunkOnlyReextractsThatChunk() {
        KnowledgeGraphStore store = newStore();
        KnowledgeChunk stable = chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。");
        KnowledgeChunk changed = chunk("阿司匹林与胃出血", "阿司匹林可能引起黑便。");
        store.rebuild(List.of(stable, changed));

        KnowledgeGraphStore.BuildReport report = store.rebuild(List.of(stable,
                chunk("阿司匹林与胃出血", "阿司匹林可能引起黑便，出现黑便要停药就医。")));

        assertFalse(report.reused());
        assertEquals(1, report.reusedChunks(), "未变切片应复用旧边");
        assertEquals(1, report.extractedChunks(), "只重抽变更的那一条");
    }

    @Test
    @DisplayName("条目移除：删除对应切片节点与全部关联边")
    void removedChunkIsCleanedUp() {
        KnowledgeGraphStore store = newStore();
        KnowledgeChunk keep = chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。");
        KnowledgeChunk removed = chunk("阿司匹林与胃出血", "阿司匹林可能引起黑便，出现黑便要停药就医。");
        store.rebuild(List.of(keep, removed));

        store.rebuild(List.of(keep));

        assertNull(store.graph().chunk(removed.title()), "已下线条目不应留在图里");
        assertTrue(store.graph().edges().stream().noneMatch(edge ->
                        edge.chunkKey().equals(removed.title())
                                || edge.fromKey().contains(removed.title())
                                || edge.toKey().contains(removed.title())),
                "已下线条目的关联边必须清掉");
        assertNotNull(store.graph().chunk(keep.title()));
    }

    @Test
    @DisplayName("库表异常：重建返回失败报告，不抛异常，图保持为空（降级）")
    void failureDegradesToEmptyGraph() {
        FakeJdbc broken = new FakeJdbc();
        broken.failure = "table missing";
        KnowledgeGraphStore store = new KnowledgeGraphStore(broken, new ObjectMapper(), knowledge,
                enricher);

        KnowledgeGraphStore.BuildReport report = store.rebuild(List.of(
                chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。")));

        assertTrue(report.message().startsWith("重建失败"), report.message());
        assertFalse(store.ready());
        assertTrue(store.graph().empty());
    }

    @Test
    @DisplayName("空知识库：清空图与元数据，返回清空提示")
    void emptyLibraryClearsGraph() {
        KnowledgeGraphStore store = newStore();
        store.rebuild(List.of(chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。")));

        KnowledgeGraphStore.BuildReport report = store.rebuild(List.of());

        assertEquals(0, report.nodes());
        assertTrue(report.message().contains("清空"), report.message());
        assertFalse(store.ready());
    }

    @Test
    @DisplayName("自检指标：stats 暴露节点/边数量、版本与就绪状态")
    void statsExposeVersionAndReady() {
        KnowledgeGraphStore store = newStore();
        store.rebuild(List.of(chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。")));

        Map<String, Object> stats = store.stats();

        assertEquals(true, stats.get("ready"));
        assertEquals(KnowledgeGraphExtractor.VERSION, stats.get("currentExtractVersion"));
        assertTrue(((Number) stats.get("nodes")).intValue() > 0);
        assertTrue(stats.containsKey("byRelation"));
    }

    @Test
    @DisplayName("关闭开关：enabled=false 时重建直接复用，不触碰库表")
    void disabledStoreDoesNothing() {
        KnowledgeGraphStore store = newStore();
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enabled", false);

        KnowledgeGraphStore.BuildReport report = store.rebuild(List.of(
                chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。")));

        assertTrue(report.reused());
        assertTrue(store.graph().empty());
        assertTrue(jdbc.statements.isEmpty(), "关闭时不应执行任何 SQL");
    }

    @Test
    @DisplayName("D2/D3：开关由关转开时不再跳过重建，且全部切片重抽；开关稳定后恢复增量跳过")
    void llmExtractSwitchForcesFullRebuild() {
        KnowledgeGraphStore store = newStore();
        List<KnowledgeChunk> chunks = List.of(
                chunk("抗凝药出血时怎么办", "华法林与阿司匹林同服会增加出血风险。"),
                chunk("阿司匹林与胃出血", "阿司匹林可能引起黑便，出现黑便要停药就医。"));

        KnowledgeGraphStore.BuildReport off = store.rebuild(chunks);
        assertEquals("false", String.valueOf(store.stats().get("llmExtractAtBuild")),
                "关闭态建图应记录 false：" + off.message());

        org.springframework.test.util.ReflectionTestUtils.setField(store, "llmExtract", true);
        KnowledgeGraphStore.BuildReport on = store.rebuild(chunks);

        assertFalse(on.reused(), "开关变化必须触发重建：" + on.message());
        assertEquals(0, on.reusedChunks(), "开关由关转开时不允许复用旧边");
        assertEquals(chunks.size(), on.extractedChunks(), "全部切片都应按新开关重抽");
        assertTrue(on.message().contains("强制全量重抽"), on.message());
        assertEquals("true", String.valueOf(store.stats().get("llmExtractAtBuild")));

        KnowledgeGraphStore.BuildReport again = store.rebuild(chunks);
        assertTrue(again.reused(), "开关稳定后应恢复增量跳过：" + again.message());
    }

    @Test
    @DisplayName("D6 预算：候选数超过 max-calls 时只调用预算内切片，其余计入 budgetSkipped")
    @SuppressWarnings("unchecked")
    void enrichRespectsBudget() {
        KnowledgeGraphStore store = newStore();
        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenReturn(LlmGraphEnricher.EnrichOutcome.empty());
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enrichMaxCalls", 1);
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enrichConcurrency", 2);

        store.rebuild(List.of(
                chunk("A", "内容一，句中不含词表实体。"),
                chunk("B", "内容二，句中不含词表实体。"),
                chunk("C", "内容三，句中不含词表实体。")));

        verify(enricher, times(1)).enrichWithUsage(any(), any());
        Map<String, Object> enrich = (Map<String, Object>) store.stats().get("enrich");
        assertEquals(3, enrich.get("candidates"));
        assertEquals(1, enrich.get("called"));
        assertEquals(2, enrich.get("budgetSkipped"));
        // D7 累计口径：candidates = called + budgetSkipped；called = succeeded + timedOut + failed
        Map<String, Object> total = (Map<String, Object>) store.stats().get("enrichTotal");
        assertEquals(3L, total.get("candidates"));
        assertEquals(1L, total.get("called"));
        assertEquals(1L, total.get("succeeded"));
        assertEquals(0L, total.get("produced"));
        assertEquals(1L, total.get("empty"), "返回空结果应计入 empty 而非直接算作有效产出");
        assertEquals(0L, total.get("timedOut"));
        assertEquals(0L, total.get("failed"));
        assertEquals(2L, total.get("budgetSkipped"));
        assertEquals(((Number) total.get("candidates")).longValue(),
                ((Number) total.get("called")).longValue()
                        + ((Number) total.get("budgetSkipped")).longValue());
        assertEquals(((Number) total.get("called")).longValue(),
                ((Number) total.get("succeeded")).longValue()
                        + ((Number) total.get("timedOut")).longValue()
                        + ((Number) total.get("failed")).longValue());
        assertEquals(((Number) total.get("succeeded")).longValue(),
                ((Number) total.get("produced")).longValue()
                        + ((Number) total.get("empty")).longValue());
    }

    @Test
    @DisplayName("G4 成本观测：增强 token 与成本计入本次构建与累计统计")
    @SuppressWarnings("unchecked")
    void enrichUsageIsExposedInStats() {
        KnowledgeGraphStore store = newStore();
        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenReturn(new LlmGraphEnricher.EnrichOutcome(
                KnowledgeGraphExtractor.Extraction.empty(),
                new LlmGraphEnricher.Usage(120, 30, 88, 0.5)));

        store.rebuild(List.of(chunk("A", "内容一，句中不含词表实体。")));

        Map<String, Object> enrich = (Map<String, Object>) store.stats().get("enrich");
        assertEquals(120, enrich.get("promptTokens"));
        assertEquals(30, enrich.get("completionTokens"));
        assertEquals(150, enrich.get("tokens"));
        assertEquals(88L, enrich.get("usageLatencyMs"));
        assertEquals(0.5, ((Number) enrich.get("estimatedCost")).doubleValue(), 1e-9);
        Map<String, Object> total = (Map<String, Object>) store.stats().get("enrichTotal");
        assertEquals(120L, total.get("promptTokens"));
        assertEquals(30L, total.get("completionTokens"));
        assertEquals(150L, total.get("tokens"));
        assertEquals(0.5, ((Number) total.get("estimatedCost")).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("G4 成本观测：增强失败不计入 token 与成本")
    @SuppressWarnings("unchecked")
    void enrichFailureDoesNotAccumulateUsage() {
        KnowledgeGraphStore store = newStore();
        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenThrow(new RuntimeException("模型异常"));

        store.rebuild(List.of(chunk("A", "内容一，句中不含词表实体。")));

        Map<String, Object> total = (Map<String, Object>) store.stats().get("enrichTotal");
        assertEquals(0L, total.get("tokens"));
        assertEquals(0.0, ((Number) total.get("estimatedCost")).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("D6 超时：单切片超时不阻断构建，超时数可在 stats 查看")
    @SuppressWarnings("unchecked")
    void enrichTimeoutDoesNotBlockBuild() {
        KnowledgeGraphStore store = newStore();
        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenAnswer(invocation -> {
            Thread.sleep(3000);
            return LlmGraphEnricher.EnrichOutcome.empty();
        });
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enrichTimeoutSeconds", 1);
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enrichConcurrency", 1);

        KnowledgeGraphStore.BuildReport report = store.rebuild(List.of(
                chunk("A", "内容一，句中不含词表实体。")));

        assertFalse(report.reused(), report.message());
        assertTrue(report.nodes() > 0, "超时后仍应保留规则抽取结果");
        Map<String, Object> enrich = (Map<String, Object>) store.stats().get("enrich");
        assertEquals(1, enrich.get("timedOut"));
    }

    @Test
    @DisplayName("D9：模型增强悬空边超阈值时整批回退，节点数与纯规则一致")
    @SuppressWarnings("unchecked")
    void rollsBackLlmDataWhenDanglingExceedsThreshold() {
        KnowledgeGraphStore store = newStore();
        store.rebuild(List.of(chunk("A", "内容一，句中不含词表实体。")));
        int baseNodes = ((Number) store.stats().get("nodes")).intValue();

        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        KnowledgeGraphNode llmNode = new KnowledgeGraphNode("entity:模型实体",
                KnowledgeGraphNode.TYPE_ENTITY, "模型实体", "", List.of("模型实体"),
                Map.of("source", "llm"), "");
        KnowledgeGraphEdge dangling = new KnowledgeGraphEdge("entity:模型实体", "entity:不存在",
                KnowledgeGraphEdge.CO_OCCURS, KnowledgeGraphEdge.weightOf(KnowledgeGraphEdge.CO_OCCURS),
                "A", "内容二，句中不含词表实体。", 0, 12, "", Map.of("source", "llm"));
        when(enricher.enrichWithUsage(any(), any())).thenReturn(new LlmGraphEnricher.EnrichOutcome(
                new KnowledgeGraphExtractor.Extraction(List.of(llmNode), List.of(dangling), Map.of()),
                LlmGraphEnricher.Usage.none()));

        // 正文变更才会重抽，标题不变便于对比节点数
        store.rebuild(List.of(chunk("A", "内容二，句中不含词表实体。")));

        assertEquals(1.0, ((Number) store.stats().get("danglingLlmRatio")).doubleValue(), 1e-6);
        assertEquals(baseNodes, ((Number) store.stats().get("nodes")).intValue(),
                "超阈值应整批回退，节点数与纯规则一致");
    }

    @Test
    @DisplayName("D9 边界：模型增强边全部可解析时保留增强数据")
    @SuppressWarnings("unchecked")
    void keepsLlmDataWhenNoDangling() {
        KnowledgeGraphStore store = newStore();
        store.rebuild(List.of(chunk("A", "内容一，句中不含词表实体。")));
        int baseNodes = ((Number) store.stats().get("nodes")).intValue();

        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        KnowledgeGraphNode llmNode = new KnowledgeGraphNode("entity:模型实体",
                KnowledgeGraphNode.TYPE_ENTITY, "模型实体", "", List.of("模型实体"),
                Map.of("source", "llm"), "");
        KnowledgeGraphEdge valid = new KnowledgeGraphEdge("entity:模型实体",
                KnowledgeGraphNode.CHUNK_PREFIX + "A", KnowledgeGraphEdge.MENTIONS,
                KnowledgeGraphEdge.W_MENTIONS, "A", "内容二，句中不含词表实体。", 0, 12, "",
                Map.of("source", "llm"));
        when(enricher.enrichWithUsage(any(), any())).thenReturn(new LlmGraphEnricher.EnrichOutcome(
                new KnowledgeGraphExtractor.Extraction(List.of(llmNode), List.of(valid), Map.of()),
                LlmGraphEnricher.Usage.none()));

        store.rebuild(List.of(chunk("A", "内容二，句中不含词表实体。")));

        assertEquals(0.0, ((Number) store.stats().get("danglingLlmRatio")).doubleValue(), 1e-6);
        assertEquals(baseNodes + 1, ((Number) store.stats().get("nodes")).intValue(),
                "边全部可解析时应保留模型补充的节点");
    }

    @Test
    @DisplayName("D9 阈值调优：阈值 0.5 时 50% 悬空恰好保留，阈值 0.49 时回退")
    @SuppressWarnings("unchecked")
    void danglingThresholdBoundary() {
        KnowledgeGraphStore store = newStore();
        store.rebuild(List.of(chunk("A", "内容一，句中不含词表实体。")));
        int baseNodes = ((Number) store.stats().get("nodes")).intValue();

        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        KnowledgeGraphNode llmNode = new KnowledgeGraphNode("entity:模型实体",
                KnowledgeGraphNode.TYPE_ENTITY, "模型实体", "", List.of("模型实体"),
                Map.of("source", "llm"), "");
        KnowledgeGraphEdge valid = new KnowledgeGraphEdge("entity:模型实体",
                KnowledgeGraphNode.CHUNK_PREFIX + "A", KnowledgeGraphEdge.MENTIONS,
                KnowledgeGraphEdge.W_MENTIONS, "A", "内容二，句中不含词表实体。", 0, 12, "",
                Map.of("source", "llm"));
        KnowledgeGraphEdge dangling = new KnowledgeGraphEdge("entity:模型实体", "entity:不存在",
                KnowledgeGraphEdge.CO_OCCURS, KnowledgeGraphEdge.weightOf(KnowledgeGraphEdge.CO_OCCURS),
                "A", "内容二，句中不含词表实体。", 0, 12, "", Map.of("source", "llm"));
        when(enricher.enrichWithUsage(any(), any())).thenReturn(new LlmGraphEnricher.EnrichOutcome(
                new KnowledgeGraphExtractor.Extraction(List.of(llmNode), List.of(valid, dangling),
                        Map.of()), LlmGraphEnricher.Usage.none()));

        org.springframework.test.util.ReflectionTestUtils.setField(store, "maxDanglingRatio", 0.5);
        store.rebuild(List.of(chunk("A", "内容二，句中不含词表实体。")));
        assertEquals(0.5, ((Number) store.stats().get("danglingLlmRatio")).doubleValue(), 1e-6);
        assertEquals(baseNodes + 1, ((Number) store.stats().get("nodes")).intValue(),
                "悬空比例恰好等于阈值时应保留增强数据");

        org.springframework.test.util.ReflectionTestUtils.setField(store, "maxDanglingRatio", 0.49);
        store.rebuild(List.of(chunk("A", "内容三，句中不含词表实体。")));
        assertEquals(baseNodes, ((Number) store.stats().get("nodes")).intValue(),
                "超过阈值应整批回退为纯规则图");
    }

    @Test
    @DisplayName("D14 配套：模型边与规则边同身份时去重，避免清理模型数据后丢失规则边")
    @SuppressWarnings("unchecked")
    void duplicateLlmEdgesAreDeduplicated() {
        KnowledgeGraphStore store = newStore();
        store.rebuild(List.of(chunk("A", "内容一，句中不含词表实体。")));
        int baseEdges = ((Number) store.stats().get("edges")).intValue();

        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        KnowledgeGraphNode llmNode = new KnowledgeGraphNode("entity:模型实体",
                KnowledgeGraphNode.TYPE_ENTITY, "模型实体", "", List.of("模型实体"),
                Map.of("source", "llm"), "");
        KnowledgeGraphEdge first = new KnowledgeGraphEdge("entity:模型实体",
                KnowledgeGraphNode.CHUNK_PREFIX + "A", KnowledgeGraphEdge.MENTIONS,
                KnowledgeGraphEdge.W_MENTIONS, "A", "内容二，句中不含词表实体。", 0, 12, "",
                Map.of("source", "llm"));
        KnowledgeGraphEdge duplicate = new KnowledgeGraphEdge("entity:模型实体",
                KnowledgeGraphNode.CHUNK_PREFIX + "A", KnowledgeGraphEdge.MENTIONS,
                KnowledgeGraphEdge.W_MENTIONS, "A", "内容二，句中不含词表实体。", 0, 12, "",
                Map.of("source", "llm"));
        when(enricher.enrichWithUsage(any(), any())).thenReturn(new LlmGraphEnricher.EnrichOutcome(
                new KnowledgeGraphExtractor.Extraction(List.of(llmNode), List.of(first, duplicate),
                        Map.of()), LlmGraphEnricher.Usage.none()));

        store.rebuild(List.of(chunk("A", "内容二，句中不含词表实体。")));

        assertEquals(baseEdges + 1, ((Number) store.stats().get("edges")).intValue(),
                "同身份模型边只应保留一条");
    }

    @Test
    @DisplayName("G1 灰度=0：增强器可用也不调用，候选为 0")
    @SuppressWarnings("unchecked")
    void grayZeroSkipsEnrichEvenWhenAvailable() {
        KnowledgeGraphStore store = newStore();
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenReturn(LlmGraphEnricher.EnrichOutcome.empty());

        store.rebuild(List.of(
                chunk("A", "内容一，句中不含词表实体。"),
                chunk("B", "内容二，句中不含词表实体。")));

        verify(enricher, never()).enrichWithUsage(any(), any());
        Map<String, Object> enrich = (Map<String, Object>) store.stats().get("enrich");
        assertEquals(0, enrich.get("candidates"));
        assertEquals(0, enrich.get("called"));
        assertEquals(0, store.stats().get("enrichGrayPercent"));
        assertEquals(0, ((Number) store.stats().get("enrichGrayPercentAtBuild")).intValue(),
                "建图后元数据应记录当前档位");
    }

    @Test
    @DisplayName("G1 灰度=100：全部候选切片都调用增强")
    @SuppressWarnings("unchecked")
    void grayHundredEnrichesEveryCandidate() {
        KnowledgeGraphStore store = newStore();
        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenReturn(LlmGraphEnricher.EnrichOutcome.empty());

        store.rebuild(List.of(
                chunk("A", "内容一，句中不含词表实体。"),
                chunk("B", "内容二，句中不含词表实体。"),
                chunk("C", "内容三，句中不含词表实体。")));

        verify(enricher, times(3)).enrichWithUsage(any(), any());
        Map<String, Object> enrich = (Map<String, Object>) store.stats().get("enrich");
        assertEquals(3, enrich.get("candidates"));
        assertEquals(3, enrich.get("called"));
        assertEquals(100, enrich.get("grayPercent"));
    }

    @Test
    @DisplayName("G1 中间档位：按 chunk_key 稳定哈希确定性分桶，且只调用命中的切片")
    @SuppressWarnings("unchecked")
    void middleGrayBucketsDeterministically() {
        KnowledgeGraphStore store = newStore();
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenReturn(LlmGraphEnricher.EnrichOutcome.empty());
        List<KnowledgeChunk> chunks = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            chunks.add(chunk("条目" + i, "内容" + i + "，句中不含词表实体。"));
        }
        int percent = 0;
        int expected = 0;
        for (int p = 1; p < 100; p++) {
            int count = 0;
            for (KnowledgeChunk item : chunks) {
                if (Math.floorMod(item.key().hashCode(), 100) < p) {
                    count++;
                }
            }
            if (count > 0 && count < chunks.size()) {
                percent = p;
                expected = count;
                break;
            }
        }
        assertTrue(percent > 0, "应存在非全量的中间档位");
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enrichGrayPercent", percent);

        store.rebuild(chunks);

        Map<String, Object> enrich = (Map<String, Object>) store.stats().get("enrich");
        assertEquals(expected, enrich.get("candidates"), "档位 " + percent + " 的候选数应与稳定哈希分桶一致");
        assertEquals(expected, enrich.get("called"));
        verify(enricher, times(expected)).enrichWithUsage(any(), any());
    }

    @Test
    @DisplayName("G1 边界：灰度 <0 视为 0，>100 视为 100，null 键不抛异常")
    @SuppressWarnings("unchecked")
    void grayPercentBoundariesAndNullKey() {
        KnowledgeGraphStore store = newStore();
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenReturn(LlmGraphEnricher.EnrichOutcome.empty());
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enrichGrayPercent", -5);

        store.rebuild(List.of(chunk("A", "内容一，句中不含词表实体。")));
        verify(enricher, never()).enrichWithUsage(any(), any());
        assertEquals(0, ((Map<String, Object>) store.stats().get("enrich")).get("candidates"));

        KnowledgeGraphStore upper = new KnowledgeGraphStore(new FakeJdbc(), new ObjectMapper(),
                knowledge, enricher);
        enableEnrich(upper);
        org.springframework.test.util.ReflectionTestUtils.setField(upper, "enrichGrayPercent", 150);
        when(enricher.available()).thenReturn(true);
        upper.rebuild(List.of(chunk("A", "内容一，句中不含词表实体。")));
        verify(enricher, times(1)).enrichWithUsage(any(), any());

        Object nullKeyInScope = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                upper, "inGrayScope", (Object) null);
        assertEquals(true, nullKeyInScope, "灰度 100 时 null 键应安全落在增强范围内");
        org.springframework.test.util.ReflectionTestUtils.setField(upper, "enrichGrayPercent", 0);
        Object nullKeyOutOfScope = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                upper, "inGrayScope", (Object) null);
        assertEquals(false, nullKeyOutOfScope, "灰度 0 时 null 键应安全落在增强范围外");
    }

    @Test
    @DisplayName("G1 档位变化：强制全量重抽并更新元数据，档位稳定后恢复跳过")
    void grayChangeForcesFullRebuild() {
        KnowledgeGraphStore store = newStore();
        org.springframework.test.util.ReflectionTestUtils.setField(store, "llmExtract", true);
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenReturn(LlmGraphEnricher.EnrichOutcome.empty());
        List<KnowledgeChunk> chunks = List.of(
                chunk("A", "内容一，句中不含词表实体。"),
                chunk("B", "内容二，句中不含词表实体。"));

        KnowledgeGraphStore.BuildReport first = store.rebuild(chunks);
        assertFalse(first.reused());
        assertTrue(store.rebuild(chunks).reused(), "档位未变应跳过");

        org.springframework.test.util.ReflectionTestUtils.setField(store, "enrichGrayPercent", 100);
        KnowledgeGraphStore.BuildReport raised = store.rebuild(chunks);
        assertFalse(raised.reused(), "档位抬升必须触发重建");
        assertEquals(0, raised.reusedChunks(), "档位变化时不复用旧边");
        assertEquals(chunks.size(), raised.extractedChunks(), "档位变化时全部切片重抽");
        assertTrue(raised.message().contains("灰度"), raised.message());
        assertEquals(100, ((Number) store.stats().get("enrichGrayPercentAtBuild")).intValue(),
                "重建后元数据应记录新档位");
        assertTrue(store.rebuild(chunks).reused(), "档位稳定后恢复跳过");
    }

    @Test
    @DisplayName("G1 开关关闭：灰度变化不触发重建")
    void grayChangeIgnoredWhenEnrichDisabled() {
        KnowledgeGraphStore store = newStore();
        List<KnowledgeChunk> chunks = List.of(chunk("A", "内容一，句中不含词表实体。"));
        store.rebuild(chunks);

        org.springframework.test.util.ReflectionTestUtils.setField(store, "enrichGrayPercent", 100);
        KnowledgeGraphStore.BuildReport report = store.rebuild(chunks);
        assertTrue(report.reused(), "增强关闭时灰度变化不应触发重建：" + report.message());
    }

    @Test
    @DisplayName("G1 异常分支：增强调用抛异常计入 failed，构建继续")
    @SuppressWarnings("unchecked")
    void enrichFailureCountsAsFailed() {
        KnowledgeGraphStore store = newStore();
        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenThrow(new RuntimeException("模型异常"));

        KnowledgeGraphStore.BuildReport report = store.rebuild(
                List.of(chunk("A", "内容一，句中不含词表实体。")));

        assertFalse(report.reused());
        Map<String, Object> enrich = (Map<String, Object>) store.stats().get("enrich");
        assertEquals(1, enrich.get("candidates"));
        assertEquals(1, enrich.get("called"));
        assertEquals(0, enrich.get("succeeded"));
        assertEquals(1, enrich.get("failed"));
        assertEquals(0, enrich.get("produced"));
    }

    @Test
    @DisplayName("G1 边界：元数据灰度值非法时按未记录处理（-1）")
    void invalidStoredGrayPercentTreatedAsMissing() {
        FakeJdbc metaOnly = new FakeJdbc();
        metaOnly.update("INSERT INTO knowledge_index_meta (meta_key, meta_value) VALUES (?, ?)",
                "graph_enrich_gray_percent", "abc");
        KnowledgeGraphStore store = new KnowledgeGraphStore(metaOnly, new ObjectMapper(),
                knowledge, enricher);

        store.load();

        assertEquals(-1, ((Number) store.stats().get("enrichGrayPercentAtBuild")).intValue());
    }

    @Test
    @DisplayName("G1 边界：中间档位下 inGrayScope 对 null 键按空串落桶，不抛异常")
    void inGrayScopeNullKeyAtMiddlePercent() {
        KnowledgeGraphStore store = newStore();
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enrichGrayPercent", 50);

        Object inScope = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                store, "inGrayScope", (Object) null);

        assertTrue((Boolean) inScope, "null 键在中间档位应按空串哈希落桶");
    }

    @Test
    @DisplayName("G1 边界：parseGrayPercent 对 null 与空白一律返回 -1")
    void parseGrayPercentNullAndBlank() {
        KnowledgeGraphStore store = newStore();

        assertEquals(-1, ((Number) org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                store, "parseGrayPercent", (Object) null)).intValue());
        assertEquals(-1, ((Number) org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                store, "parseGrayPercent", "   ")).intValue());
    }

    @Test
    @DisplayName("边界：任务查询传 null 或不存在的 id 都返回 null，不抛异常")
    void taskLookupBoundary() {
        KnowledgeGraphStore store = newStore();

        assertNull(store.task(null));
        assertNull(store.task("missing-task"));
    }

    @Test
    @DisplayName("边界：seed(null) 注入空图，seed(非空) 直接替换内存图")
    void seedHandlesNullAndGraph() {
        KnowledgeGraphStore store = newStore();

        store.seed(KnowledgeGraph.EMPTY);
        assertTrue(store.graph().empty());
        store.seed(null);
        assertTrue(store.graph().empty());
    }

    @Test
    @DisplayName("边界：rebuild(null) 视为空知识库，清空图并返回清空提示")
    void rebuildNullSourceClearsGraph() {
        KnowledgeGraphStore store = newStore();

        KnowledgeGraphStore.BuildReport report = store.rebuild(null);

        assertTrue(report.message().contains("清空"), report.message());
        assertTrue(store.graph().empty());
    }

    @Test
    @DisplayName("边界：enabled=false 时 ready 返回 false，init 不访问库表")
    void disabledReadyAndInit() {
        KnowledgeGraphStore store = newStore();
        org.springframework.test.util.ReflectionTestUtils.setField(store, "enabled", false);

        assertFalse(store.ready());
        store.init();

        assertTrue(store.graph().empty(), "关闭时 init 不应构建图");
    }

    @Test
    @DisplayName("边界：enabled=true 时 init 从库表加载，空库加载后 ready 仍为 false")
    void enabledInitLoadsGraph() {
        KnowledgeGraphStore store = newStore();

        store.init();

        assertTrue(store.graph().empty(), "空库加载后图仍为空");
        assertFalse(store.ready(), "空库加载后 ready 仍为 false");
    }

    @Test
    @DisplayName("边界：增强器为 null 时跳过增强，规则构建照常")
    void nullEnricherSkipsEnrich() {
        KnowledgeGraphStore store = new KnowledgeGraphStore(jdbc, new ObjectMapper(), knowledge, null);

        KnowledgeGraphStore.BuildReport report = store.rebuild(
                List.of(chunk("A", "内容一，句中不含词表实体。")));

        assertFalse(report.reused());
        assertTrue(report.nodes() > 0, "增强器缺失不应影响规则抽取");
    }

    @Test
    @DisplayName("边界：增强返回 null 结果按空处理，不中断构建")
    void nullEnrichResultIsIgnored() {
        KnowledgeGraphStore store = newStore();
        enableEnrich(store);
        when(enricher.available()).thenReturn(true);
        when(enricher.enrichWithUsage(any(), any())).thenReturn(null);

        KnowledgeGraphStore.BuildReport report = store.rebuild(
                List.of(chunk("A", "内容一，句中不含词表实体。")));

        assertFalse(report.reused());
        assertTrue(report.nodes() > 0, "null 增强结果不应影响规则抽取");
    }

    /** 内存假表：只实现 store 用到的语句，行为与 MySQL 语义保持一致 */
    private static final class FakeJdbc extends JdbcTemplate {

        private final Map<String, Map<String, Object>> nodeRows = new LinkedHashMap<>();
        private final Map<String, Map<String, Object>> edgeRows = new LinkedHashMap<>();
        private final Map<String, String> metaRows = new LinkedHashMap<>();
        private final List<String> statements = new ArrayList<>();
        private String failure;

        private void failIfNeeded() {
            if (failure != null) {
                throw new IllegalStateException(failure);
            }
        }

        @Override
        public int update(String sql) {
            return handleUpdate(sql, new Object[0]);
        }

        @Override
        public int update(String sql, Object... args) {
            return handleUpdate(sql, args == null ? new Object[0] : args);
        }

        private int handleUpdate(String sql, Object[] args) {
            failIfNeeded();
            statements.add(sql);
            if (sql.startsWith("DELETE FROM knowledge_graph_node")) {
                nodeRows.clear();
                return 1;
            }
            if (sql.startsWith("DELETE FROM knowledge_graph_edge WHERE chunk_key IN")) {
                List<String> stale = texts(args);
                edgeRows.values().removeIf(row -> stale.contains(String.valueOf(row.get("chunk_key"))));
                return stale.size();
            }
            if (sql.startsWith("DELETE FROM knowledge_graph_edge WHERE from_key IN")) {
                List<String> stale = texts(args);
                edgeRows.values().removeIf(row -> stale.contains(String.valueOf(row.get("from_key")))
                        || stale.contains(String.valueOf(row.get("to_key"))));
                return stale.size();
            }
            if (sql.startsWith("DELETE FROM knowledge_graph_edge")) {
                edgeRows.clear();
                return 1;
            }
            if (sql.startsWith("INSERT INTO knowledge_index_meta") && args.length >= 2) {
                metaRows.put(String.valueOf(args[0]), String.valueOf(args[1]));
                return 1;
            }
            return 0;
        }

        @Override
        public int[] batchUpdate(String sql, List<Object[]> batchArgs) {
            failIfNeeded();
            statements.add(sql);
            if (sql.startsWith("INSERT INTO knowledge_graph_node")) {
                for (Object[] row : batchArgs) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("node_key", row[0]);
                    map.put("node_type", row[1]);
                    map.put("name", row[2]);
                    map.put("category", row[3]);
                    map.put("aliases", row[4]);
                    map.put("props_json", row[5]);
                    map.put("content_hash", row[6]);
                    nodeRows.put(String.valueOf(row[0]), map);
                }
            } else if (sql.startsWith("INSERT INTO knowledge_graph_edge")) {
                for (Object[] row : batchArgs) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("edge_key", row[0]);
                    map.put("from_key", row[1]);
                    map.put("to_key", row[2]);
                    map.put("relation", row[3]);
                    map.put("weight", row[4]);
                    map.put("chunk_key", row[5]);
                    map.put("snippet", row[6]);
                    map.put("offset_start", row[7]);
                    map.put("offset_end", row[8]);
                    map.put("content_hash", row[9]);
                    map.put("props_json", row[10]);
                    edgeRows.put(String.valueOf(row[0]), map);
                }
            }
            return new int[batchArgs.size()];
        }

        @Override
        public List<Map<String, Object>> queryForList(String sql) {
            failIfNeeded();
            if (sql.contains("FROM knowledge_graph_node WHERE node_type = 'CHUNK'")) {
                List<Map<String, Object>> result = new ArrayList<>();
                for (Map<String, Object> row : nodeRows.values()) {
                    if ("CHUNK".equals(row.get("node_type"))) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("node_key", row.get("node_key"));
                        item.put("content_hash", row.get("content_hash"));
                        result.add(item);
                    }
                }
                return result;
            }
            if (sql.contains("FROM knowledge_graph_node")) {
                return new ArrayList<>(nodeRows.values());
            }
            if (sql.contains("FROM knowledge_graph_edge")) {
                return new ArrayList<>(edgeRows.values());
            }
            return List.of();
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> elementType) {
            failIfNeeded();
            return List.of();
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
            failIfNeeded();
            if (args != null && args.length > 0) {
                String value = metaRows.get(String.valueOf(args[0]));
                if (value != null) {
                    return List.of(elementType.cast(value));
                }
            }
            return List.of();
        }

        private static List<String> texts(Object[] args) {
            List<String> values = new ArrayList<>(args.length);
            for (Object arg : args) {
                values.add(String.valueOf(arg));
            }
            return values;
        }
    }
}

