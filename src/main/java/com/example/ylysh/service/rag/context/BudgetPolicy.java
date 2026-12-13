package com.example.ylysh.service.rag.context;

/**
 * 预算策略：判定切片是否可纳入、以及单条正文的字符上限。
 * <p>
 * 预留扩展点：后续可按业务域、证据等级、媒体类型做差异化配额，只需替换实现，
 * 无需改动 {@link DefaultContextBudgeter} 的扣减与校验主流程。
 */
public interface BudgetPolicy {

    /** 是否接受该切片（例如过滤空白、黑名单来源） */
    boolean accept(ContextSlice slice);

    /** 该切片正文允许的最大字符数 */
    int maxSliceChars(ContextSlice slice, Budget budget);
}
