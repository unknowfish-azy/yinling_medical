package com.example.ylysh.service.rag.context;

import java.util.List;

/**
 * 一次预算分配结果。
 *
 * @param included      实际纳入的切片（保持输入顺序，超长正文已截断）
 * @param dropped       被丢弃的切片及原因，供轨迹与调参使用
 * @param usedChars     文档 + 媒体已消耗字符
 * @param graphUsedChars 图谱已消耗字符
 * @param remainingChars 剩余可用文档预算
 * @param truncated     是否有切片正文被截断
 */
public record Allocation(List<ContextSlice> included, List<Drop> dropped,
                         int usedChars, int graphUsedChars, int remainingChars,
                         boolean truncated) {

    public Allocation {
        included = included == null ? List.of() : List.copyOf(included);
        dropped = dropped == null ? List.of() : List.copyOf(dropped);
    }

    public boolean isEmpty() {
        return included.isEmpty();
    }

    public int droppedCount() {
        return dropped.size();
    }

    /** 被丢弃原因：便于轨迹记录与后续调优 */
    public enum DropReason {
        NULL_SLICE, BLANK, REJECTED, LOW_SCORE, NO_BUDGET
    }

    /** 单条丢弃记录 */
    public record Drop(ContextSlice slice, DropReason reason) {
    }

    /** 渲染文档/媒体上下文，格式与 {@code RagAnswerService.generate} 对齐 */
    public String contextText() {
        StringBuilder context = new StringBuilder();
        int index = 1;
        for (ContextSlice slice : included) {
            if (slice.kind() == SliceKind.GRAPH) {
                continue;
            }
            context.append('[').append(index++).append("] ").append(slice.title()).append('\n');
            if (!slice.metaLine().isEmpty()) {
                context.append(slice.metaLine()).append('\n');
            }
            context.append(slice.content()).append("\n\n");
        }
        return context.toString().trim();
    }

    /** 渲染图谱关联块，只列链路标题 */
    public String graphText() {
        StringBuilder block = new StringBuilder();
        for (ContextSlice slice : included) {
            if (slice.kind() != SliceKind.GRAPH) {
                continue;
            }
            block.append(slice.content()).append('\n');
        }
        return block.toString().trim();
    }
}
