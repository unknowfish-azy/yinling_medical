package com.example.ylysh.service.rag.context;

import java.util.List;

/**
 * 上下文预算器：把「相关性排序后的切片」按预算裁剪为可送入提示词的内容。
 * <p>
 * 只负责预算与裁剪，不负责检索、排序与渲染策略之外的任何业务逻辑，
 * 便于脱离 Spring 上下文做单元测试，也便于后续替换实现（如按 token 而非字符预算）。
 */
public interface ContextBudgeter {

    /**
     * 按预算分配切片。
     *
     * @param slices 已按相关性排序的切片，可为 null
     * @param budget 预算，不可为 null 且必须合法
     * @return 分配结果，永不为 null
     * @throws IllegalArgumentException 预算非法
     */
    Allocation allocate(List<ContextSlice> slices, Budget budget);
}
