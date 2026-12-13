package com.example.ylysh.service.rag.context;

/**
 * 默认预算策略：文本最宽松、媒体收紧、图谱走独立预算。
 * <p>
 * 阈值与现有链路保持一致：PDR 子块上限 180（{@code max-chars-per-child}）、
 * 媒体切片 {@code care.multimodal.chunk-chars=400}、图谱 {@code MAX_GRAPH_CONTEXT_CHARS=400}。
 */
public class DefaultBudgetPolicy implements BudgetPolicy {

    /** 文本条目单条正文上限 */
    private static final int DOCUMENT_CAP = 800;
    /** 媒体条目单条正文上限 */
    private static final int MEDIA_CAP = 400;

    @Override
    public boolean accept(ContextSlice slice) {
        // ContextSlice 构造器已保证 content 非 null，这里只需判空切片本身与空白内容
        return slice != null && !slice.content().isBlank();
    }

    @Override
    public int maxSliceChars(ContextSlice slice, Budget budget) {
        int cap = budget.maxSliceChars() > 0 ? budget.maxSliceChars() : Integer.MAX_VALUE;
        if (slice.kind() == SliceKind.MEDIA) {
            return Math.min(cap, MEDIA_CAP);
        }
        if (slice.kind() == SliceKind.GRAPH) {
            return Math.max(0, budget.graphChars());
        }
        return Math.min(cap, DOCUMENT_CAP);
    }
}
