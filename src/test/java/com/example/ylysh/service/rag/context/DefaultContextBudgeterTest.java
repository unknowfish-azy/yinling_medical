package com.example.ylysh.service.rag.context;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DefaultContextBudgeter} 单元测试：正常流程、边界场景、异常场景三类覆盖。
 * 断言以「字符成本 = 标题 + 正文 + 来源行 + 4」为口径，与实现严格对齐。
 */
class DefaultContextBudgeterTest {

    private final DefaultContextBudgeter budgeter = new DefaultContextBudgeter();

    private static Budget budget(int total, int graph, int maxSlice, double minScore) {
        return new Budget(total, graph, maxSlice, minScore);
    }

    @Test
    @DisplayName("正常流程：按输入顺序纳入、逐条扣减预算、保持顺序")
    void allocateIncludesInOrderAndChargesBudget() {
        Allocation allocation = budgeter.allocate(List.of(
                ContextSlice.document("甲", "1234"),
                ContextSlice.document("乙", "5678")), budget(100, 0, 180, 0));

        assertEquals(2, allocation.included().size());
        assertEquals("甲", allocation.included().get(0).title());
        assertEquals("乙", allocation.included().get(1).title());
        // 单条成本 = 标题1 + 正文4 + 来源行0 + 固定4 = 9
        assertEquals(18, allocation.usedChars());
        assertEquals(82, allocation.remainingChars());
        assertFalse(allocation.truncated());
        assertTrue(allocation.dropped().isEmpty());
        assertEquals("[1] 甲", allocation.contextText().lines().findFirst().orElseThrow());
    }

    @Test
    @DisplayName("正常流程：预算耗尽后停止纳入，其余切片记录 NO_BUDGET")
    void allocateStopsWhenBudgetExhausted() {
        Allocation allocation = budgeter.allocate(List.of(
                ContextSlice.document("甲", "1234"),
                ContextSlice.document("乙", "5678"),
                ContextSlice.document("丙", "9012")), budget(18, 0, 180, 0));

        assertEquals(2, allocation.included().size());
        assertEquals(1, allocation.droppedCount());
        assertEquals(Allocation.DropReason.NO_BUDGET, allocation.dropped().get(0).reason());
        assertEquals(0, allocation.remainingChars());
    }

    @Test
    @DisplayName("正常流程：单条正文超过上限时按字符截断并标记 truncated")
    void allocateTruncatesOversizedSlice() {
        Allocation allocation = budgeter.allocate(
                List.of(ContextSlice.document("T", "abcdefghij")), budget(100, 0, 5, 0));

        assertEquals(1, allocation.included().size());
        assertEquals("abcde", allocation.included().get(0).content());
        assertTrue(allocation.truncated());
        // 成本 = 标题1 + 截断后正文5 + 固定4 = 10
        assertEquals(10, allocation.usedChars());
    }

    @Test
    @DisplayName("边界场景：剩余额度不足以容纳标题与来源行时丢弃该切片")
    void allocateDropsSliceWhenOverheadExceedsRemaining() {
        // 标题1 + 固定4 = 5，总预算 5，剩余额度为 0，无法容纳任何正文
        Allocation allocation = budgeter.allocate(
                List.of(ContextSlice.document("T", "abcd")), budget(5, 0, 180, 0));

        assertTrue(allocation.isEmpty());
        assertEquals(Allocation.DropReason.NO_BUDGET, allocation.dropped().get(0).reason());
    }

    @Test
    @DisplayName("边界场景：图谱切片使用独立预算，不占用文本额度")
    void allocateUsesSeparateGraphBudget() {
        Allocation allocation = budgeter.allocate(List.of(
                ContextSlice.document("D", "1234567890"),
                ContextSlice.graph("G", "x")), budget(10, 20, 180, 0));

        // 文本：标题1 + 固定4 = 5，剩余 10-5=5，正文截断为 5
        assertEquals(10, allocation.usedChars());
        assertEquals(0, allocation.remainingChars());
        // 图谱：标题1 + 固定4 = 5，正文 "- 《G》 ← x" 9 字，均计入图谱预算
        assertEquals(14, allocation.graphUsedChars());
        assertEquals("- 《G》 ← x", allocation.graphText());
    }

    @Test
    @DisplayName("边界场景：低于最低分的切片被丢弃，不低于的纳入")
    void allocateDropsLowScoreSlices() {
        ContextSlice low = new ContextSlice("低", "1234", "", SliceKind.DOCUMENT, 0.3);
        ContextSlice high = new ContextSlice("高", "5678", "", SliceKind.DOCUMENT, 0.6);

        Allocation allocation = budgeter.allocate(List.of(low, high), budget(100, 0, 180, 0.5));

        assertEquals(1, allocation.included().size());
        assertEquals("高", allocation.included().get(0).title());
        assertEquals(Allocation.DropReason.LOW_SCORE, allocation.dropped().get(0).reason());
    }

    @Test
    @DisplayName("边界场景：空白正文切片被丢弃")
    void allocateDropsBlankSlice() {
        Allocation allocation = budgeter.allocate(
                List.of(new ContextSlice("T", "   ", "", SliceKind.DOCUMENT, 0)), budget(100, 0, 180, 0));

        assertTrue(allocation.isEmpty());
        assertEquals(Allocation.DropReason.BLANK, allocation.dropped().get(0).reason());
    }

    @Test
    @DisplayName("边界场景：null 元素被跳过并记录 NULL_SLICE")
    void allocateSkipsNullElement() {
        List<ContextSlice> slices = new ArrayList<>();
        slices.add(null);

        Allocation allocation = budgeter.allocate(slices, budget(100, 0, 180, 0));

        assertTrue(allocation.isEmpty());
        assertEquals(Allocation.DropReason.NULL_SLICE, allocation.dropped().get(0).reason());
    }

    @Test
    @DisplayName("边界场景：空列表与 null 列表都返回空分配，不抛异常")
    void allocateHandlesEmptyAndNullList() {
        Allocation empty = budgeter.allocate(List.of(), budget(100, 0, 180, 0));
        Allocation nil = budgeter.allocate(null, budget(100, 0, 180, 0));

        assertTrue(empty.isEmpty());
        assertTrue(nil.isEmpty());
        assertEquals(100, empty.remainingChars());
        assertEquals(100, nil.remainingChars());
    }

    @Test
    @DisplayName("边界场景：minScore<=0 时不启用低分过滤")
    void allocateKeepsLowScoreWhenFilterDisabled() {
        ContextSlice low = new ContextSlice("低", "1234", "", SliceKind.DOCUMENT, 0.1);

        Allocation allocation = budgeter.allocate(List.of(low), budget(100, 0, 180, 0));

        assertEquals(1, allocation.included().size());
        assertTrue(allocation.dropped().isEmpty());
    }

    @Test
    @DisplayName("扩展点：自定义预算策略拒绝切片时记录 REJECTED")
    void allocateHonorsCustomPolicy() {
        BudgetPolicy rejectAll = new BudgetPolicy() {
            @Override
            public boolean accept(ContextSlice slice) {
                return false;
            }

            @Override
            public int maxSliceChars(ContextSlice slice, Budget budget) {
                return 10;
            }
        };

        Allocation allocation = new DefaultContextBudgeter(rejectAll)
                .allocate(List.of(ContextSlice.document("T", "1234")), budget(100, 0, 180, 0));

        assertTrue(allocation.isEmpty());
        assertEquals(Allocation.DropReason.REJECTED, allocation.dropped().get(0).reason());
    }

    @Test
    @DisplayName("扩展点：策略为 null 时回退默认策略，行为不变")
    void allocateFallsBackToDefaultPolicy() {
        Allocation allocation = new DefaultContextBudgeter(null)
                .allocate(List.of(ContextSlice.document("T", "1234")), budget(100, 0, 180, 0));

        assertEquals(1, allocation.included().size());
    }

    @Test
    @DisplayName("渲染：contextText 只含文档/媒体，graphText 只含图谱")
    void allocationRenderingSeparatesGraph() {
        Allocation allocation = budgeter.allocate(List.of(
                ContextSlice.document("甲", "1234"),
                ContextSlice.graph("G", "x"),
                ContextSlice.media("图", "5678", "媒体类型：图片")), budget(100, 20, 180, 0));

        assertTrue(allocation.contextText().contains("[1] 甲"));
        assertTrue(allocation.contextText().contains("[2] 图"));
        assertFalse(allocation.contextText().contains("《G》"));
        assertEquals("- 《G》 ← x", allocation.graphText());
    }

    @Test
    @DisplayName("异常场景：预算为 null 抛 IllegalArgumentException")
    void allocateRejectsNullBudget() {
        assertThrows(IllegalArgumentException.class,
                () -> budgeter.allocate(List.of(), null));
    }

    @Test
    @DisplayName("异常场景：总预算非正抛 IllegalArgumentException")
    void allocateRejectsNonPositiveTotal() {
        assertThrows(IllegalArgumentException.class,
                () -> budgeter.allocate(List.of(), budget(0, 0, 180, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> budgeter.allocate(List.of(), budget(-1, 0, 180, 0)));
    }

    @Test
    @DisplayName("异常场景：图谱预算为负抛 IllegalArgumentException")
    void allocateRejectsNegativeGraphBudget() {
        assertThrows(IllegalArgumentException.class,
                () -> budgeter.allocate(List.of(), budget(100, -1, 180, 0)));
    }

    @Test
    @DisplayName("异常场景：单条上限非正抛 IllegalArgumentException")
    void allocateRejectsNonPositiveSliceCap() {
        assertThrows(IllegalArgumentException.class,
                () -> budgeter.allocate(List.of(), budget(100, 0, 0, 0)));
    }

    @Test
    @DisplayName("异常场景：最低分为负抛 IllegalArgumentException")
    void allocateRejectsNegativeMinScore() {
        assertThrows(IllegalArgumentException.class,
                () -> budgeter.allocate(List.of(), budget(100, 0, 180, -0.1)));
    }
}
