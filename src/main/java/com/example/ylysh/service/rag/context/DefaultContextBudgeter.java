package com.example.ylysh.service.rag.context;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 默认上下文预算器：按输入顺序纳入切片，按字符扣减预算，超预算停止并记录原因。
 * <p>
 * 设计约束：
 * <ul>
 *   <li><b>不重排</b>：输入顺序即相关性顺序，预算器只做「纳入/截断/丢弃」；</li>
 *   <li><b>额度扣减透明</b>：每条成本 = 标题 + 正文 + 来源行 + 固定分隔，剩余额度实时可查；</li>
 *   <li><b>低相关先行丢弃</b>：低于 {@code minScore} 的切片不进预算，避免占用正文额度；</li>
 *   <li><b>图谱独立预算</b>：图谱块不占用文本额度，与 {@code MAX_GRAPH_CONTEXT_CHARS} 的既有约束一致；</li>
 *   <li><b>只截断不扩容</b>：单条正文超过上限时按字符截断，绝不突破总预算。</li>
 * </ul>
 */
@Component
public class DefaultContextBudgeter implements ContextBudgeter {

    private final BudgetPolicy policy;

    public DefaultContextBudgeter() {
        this(new DefaultBudgetPolicy());
    }

    public DefaultContextBudgeter(BudgetPolicy policy) {
        this.policy = policy == null ? new DefaultBudgetPolicy() : policy;
    }

    @Override
    public Allocation allocate(List<ContextSlice> slices, Budget budget) {
        validate(budget);
        int total = budget.totalChars();
        int graphBudget = budget.graphChars();
        int used = 0;
        int graphUsed = 0;
        boolean truncated = false;
        List<ContextSlice> included = new ArrayList<>();
        List<Allocation.Drop> dropped = new ArrayList<>();
        List<ContextSlice> safe = slices == null ? List.of() : slices;

        for (ContextSlice slice : safe) {
            if (slice == null) {
                dropped.add(new Allocation.Drop(null, Allocation.DropReason.NULL_SLICE));
                continue;
            }
            if (slice.content().isBlank()) {
                dropped.add(new Allocation.Drop(slice, Allocation.DropReason.BLANK));
                continue;
            }
            if (!policy.accept(slice)) {
                dropped.add(new Allocation.Drop(slice, Allocation.DropReason.REJECTED));
                continue;
            }
            if (budget.minScore() > 0 && slice.score() < budget.minScore()) {
                dropped.add(new Allocation.Drop(slice, Allocation.DropReason.LOW_SCORE));
                continue;
            }
            boolean graph = slice.kind() == SliceKind.GRAPH;
            int remaining = graph ? graphBudget - graphUsed : total - used;
            if (remaining <= 0) {
                dropped.add(new Allocation.Drop(slice, Allocation.DropReason.NO_BUDGET));
                continue;
            }
            int overhead = slice.title().length() + slice.metaLine().length() + 4;
            int allowed = Math.min(policy.maxSliceChars(slice, budget), remaining - overhead);
            if (allowed <= 0) {
                dropped.add(new Allocation.Drop(slice, Allocation.DropReason.NO_BUDGET));
                continue;
            }
            String content = slice.content();
            String finalContent = content;
            if (content.length() > allowed) {
                finalContent = content.substring(0, allowed);
                truncated = true;
            }
            included.add(new ContextSlice(slice.title(), finalContent, slice.metaLine(),
                    slice.kind(), slice.score()));
            if (graph) {
                graphUsed += overhead + finalContent.length();
            } else {
                used += overhead + finalContent.length();
            }
        }
        return new Allocation(List.copyOf(included), List.copyOf(dropped), used, graphUsed,
                total - used, truncated);
    }

    /** 预算非法即失败：宁可显式报错，也不静默按另一个预算裁剪 */
    private void validate(Budget budget) {
        if (budget == null) {
            throw new IllegalArgumentException("上下文预算不能为 null");
        }
        if (budget.totalChars() <= 0) {
            throw new IllegalArgumentException("上下文总预算必须大于 0");
        }
        if (budget.graphChars() < 0) {
            throw new IllegalArgumentException("图谱预算不能为负");
        }
        if (budget.maxSliceChars() <= 0) {
            throw new IllegalArgumentException("单条正文上限必须大于 0");
        }
        if (budget.minScore() < 0) {
            throw new IllegalArgumentException("最低相关性分数不能为负");
        }
    }
}
