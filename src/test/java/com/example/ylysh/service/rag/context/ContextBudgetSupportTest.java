package com.example.ylysh.service.rag.context;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 预算器配套模型与适配器测试：{@link ContextSlice}、{@link Budget}、
 * {@link DefaultBudgetPolicy}、{@link ContextSlices} 以及 {@link Allocation} 的空值归一化。
 */
class ContextBudgetSupportTest {

    @Test
    @DisplayName("ContextSlice：null 字段归一化为空串，null 类型回退 DOCUMENT")
    void sliceNormalizesNullFields() {
        ContextSlice slice = new ContextSlice(null, null, null, null, 0);

        assertEquals("", slice.title());
        assertEquals("", slice.content());
        assertEquals("", slice.metaLine());
        assertEquals(SliceKind.DOCUMENT, slice.kind());
        assertEquals(4, slice.cost());
    }

    @Test
    @DisplayName("ContextSlice：静态工厂产出对应类型")
    void sliceFactories() {
        assertEquals(SliceKind.DOCUMENT, ContextSlice.document("T", "C").kind());
        assertEquals(SliceKind.MEDIA, ContextSlice.media("T", "C", "M").kind());
        assertEquals(SliceKind.GRAPH, ContextSlice.graph("T", "E").kind());
        assertEquals("- 《T》 ← E", ContextSlice.graph("T", "E").content());
    }

    @Test
    @DisplayName("Budget：of 使用默认单条上限，defaultBudget 对齐既有硬上限")
    void budgetFactories() {
        Budget of = Budget.of(100, 40);
        assertEquals(100, of.totalChars());
        assertEquals(40, of.graphChars());
        assertEquals(180, of.maxSliceChars());

        Budget defaults = Budget.defaultBudget();
        assertEquals(2400, defaults.totalChars());
        assertEquals(400, defaults.graphChars());
        assertEquals(180, defaults.maxSliceChars());
        assertEquals(0, defaults.minScore());
    }

    @Test
    @DisplayName("DefaultBudgetPolicy：文本上限 800、媒体 400、图谱跟随图谱预算")
    void policyCapsByKind() {
        DefaultBudgetPolicy policy = new DefaultBudgetPolicy();
        Budget budget = new Budget(5000, 400, 1000, 0);

        assertEquals(800, policy.maxSliceChars(ContextSlice.document("T", "C"), budget));
        assertEquals(400, policy.maxSliceChars(ContextSlice.media("T", "C", "M"), budget));
        assertEquals(400, policy.maxSliceChars(ContextSlice.graph("T", "E"), budget));
    }

    @Test
    @DisplayName("DefaultBudgetPolicy：预算单条上限小于类型上限时取更小的额度")
    void policyRespectsBudgetCap() {
        DefaultBudgetPolicy policy = new DefaultBudgetPolicy();
        Budget budget = new Budget(5000, 400, 100, 0);

        assertEquals(100, policy.maxSliceChars(ContextSlice.document("T", "C"), budget));
        assertEquals(100, policy.maxSliceChars(ContextSlice.media("T", "C", "M"), budget));
    }

    @Test
    @DisplayName("DefaultBudgetPolicy：预算单条上限为 0 时回退类型上限")
    void policyFallsBackWhenBudgetCapIsZero() {
        DefaultBudgetPolicy policy = new DefaultBudgetPolicy();
        Budget budget = new Budget(5000, 400, 0, 0);

        assertEquals(800, policy.maxSliceChars(ContextSlice.document("T", "C"), budget));
        assertEquals(400, policy.maxSliceChars(ContextSlice.media("T", "C", "M"), budget));
        assertEquals(400, policy.maxSliceChars(ContextSlice.graph("T", "E"), budget));
    }

    @Test
    @DisplayName("DefaultBudgetPolicy：accept 拒绝 null 与空白内容")
    void policyAcceptRejectsBlank() {
        DefaultBudgetPolicy policy = new DefaultBudgetPolicy();

        assertFalse(policy.accept(null));
        assertFalse(policy.accept(new ContextSlice("T", "  ", "", SliceKind.DOCUMENT, 0)));
        assertTrue(policy.accept(ContextSlice.document("T", "C")));
    }

    @Test
    @DisplayName("Allocation：null 列表归一化为空列表")
    void allocationNormalizesNullLists() {
        Allocation allocation = new Allocation(null, null, 0, 0, 0, false);

        assertTrue(allocation.included().isEmpty());
        assertTrue(allocation.dropped().isEmpty());
        assertFalse(allocation.truncated());
        assertEquals(0, allocation.droppedCount());
    }

    @Test
    @DisplayName("ContextSlices：fromHit 映射文本条目的来源行")
    void fromHitMapsDocument() {
        Map<String, Object> hit = new HashMap<>();
        hit.put("title", "条目");
        hit.put("content", "正文");
        hit.put("source", "《护理手册》");
        hit.put("issuer", "护理部");
        hit.put("reviewedAt", "2026-12-01");
        hit.put("evidenceLevel", "A");

        ContextSlice slice = ContextSlices.fromHit(hit, 0.8);

        assertEquals(SliceKind.DOCUMENT, slice.kind());
        assertEquals("条目", slice.title());
        assertEquals("正文", slice.content());
        assertTrue(slice.metaLine().contains("《护理手册》"));
        assertTrue(slice.metaLine().contains("2026-12-01"));
        assertEquals(0.8, slice.score());
    }

    @Test
    @DisplayName("ContextSlices：fromHit 映射媒体条目的来源行")
    void fromHitMapsMedia() {
        Map<String, Object> hit = new HashMap<>();
        hit.put("title", "图");
        hit.put("content", "段落");
        hit.put("fromMedia", true);
        hit.put("mediaLabel", "图片");
        hit.put("fileName", "a.png");
        hit.put("locator", "00:01:02");

        ContextSlice slice = ContextSlices.fromHit(hit, 0.5);

        assertEquals(SliceKind.MEDIA, slice.kind());
        assertTrue(slice.metaLine().contains("图片"));
        assertTrue(slice.metaLine().contains("a.png"));
        assertTrue(slice.metaLine().contains("00:01:02"));
    }

    @Test
    @DisplayName("ContextSlices：fromHit(null) 返回 null；缺失字段以空串兜底")
    void fromHitNullAndMissingFields() {
        assertNull(ContextSlices.fromHit(null, 0));

        ContextSlice slice = ContextSlices.fromHit(new HashMap<>(), 0);
        assertEquals("", slice.title());
        assertEquals("", slice.content());
        assertTrue(slice.metaLine().contains("来源："));
    }

    @Test
    @DisplayName("ContextSlices：fromHits 保持顺序，null 入参返回空列表")
    void fromHitsKeepsOrder() {
        List<Map<String, Object>> hits = new ArrayList<>();
        Map<String, Object> first = new HashMap<>();
        first.put("title", "一");
        hits.add(first);
        hits.add(null);

        List<ContextSlice> slices = ContextSlices.fromHits(hits);
        assertEquals(2, slices.size());
        assertEquals("一", slices.get(0).title());
        assertNull(slices.get(1));

        assertTrue(ContextSlices.fromHits(null).isEmpty());
    }

    @Test
    @DisplayName("ContextSlices：graph 产出图谱切片且内容非空")
    void graphFactoryProducesNonBlankContent() {
        ContextSlice slice = ContextSlices.graph("高血压", "用药/护理");

        assertEquals(SliceKind.GRAPH, slice.kind());
        assertTrue(slice.content().contains("高血压"));
        assertTrue(slice.content().contains("用药/护理"));
    }
}
