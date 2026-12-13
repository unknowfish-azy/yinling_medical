package com.example.ylysh.service.rag.context;

/**
 * 上下文预算。
 * <p>
 * 数值不做归一化，非法值（总预算非正、单条上限非正、图谱预算为负）由
 * {@link DefaultContextBudgeter} 统一校验并抛出 {@link IllegalArgumentException}，
 * 避免「静默变成另一个预算」导致难以排查的召回质量变化。
 * <p>
 * 默认值对齐现有硬上限：文本 2400、图谱 400、单条正文 180（与 PDR 子块上限一致）、低分阈值 0（不过滤）。
 *
 * @param totalChars    文档 + 媒体的总字符预算
 * @param graphChars    图谱关联块的独立字符预算
 * @param maxSliceChars 单条正文的字符上限，超出截断
 * @param minScore      低于该分数的切片丢弃；{@code <= 0} 表示不启用低分过滤
 */
public record Budget(int totalChars, int graphChars, int maxSliceChars, double minScore) {

    public static Budget of(int totalChars, int graphChars) {
        return new Budget(totalChars, graphChars, 180, 0);
    }

    public static Budget defaultBudget() {
        return new Budget(2400, 400, 180, 0);
    }
}
