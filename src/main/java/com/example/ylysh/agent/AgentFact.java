package com.example.ylysh.agent;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 一条可核验的事实槽位：某个指标、它的值、单位与统计窗口。
 * <p>
 * 为什么需要它：{@link GroundingGuard} 原先只校验"答复里的数字有没有在工具结果里出现过"，
 * 但工具结果里同时存在 {@code 依从率 82}、{@code 风险分 82}、{@code 应服 82 剂} 时，
 * 答复写"依从率 82%"与"风险分 82"都能通过。医疗场景里这种<b>串位</b>比凭空编造更危险——
 * 它看起来有出处，家属会据此做决定，而实际依据是另一项指标。
 * <p>
 * 有了槽位，校验就能从"数字存在"升级为"数字挂对了指标"：数值必须与该指标的值一致，
 * 且答复中数字邻近位置出现的称呼必须指向同一指标。
 * <p>
 * <b>命名约定（重要）</b>：{@code aliases} 只放<b>本指标独有</b>的说法。像"漏服"这种
 * 「疑似漏服」「严重漏服」共用的后缀不能放进 aliases，否则邻近匹配会把 2 次疑似漏服
 * 判成严重漏服。共享词请留给各自的完整标签。
 *
 * @param metric 稳定英文键，如 {@code adherence}；同时作为模型可能使用的英文称呼
 * @param label  答复里最常用的中文说法，如"依从率"
 * @param value  答复里会出现的数字形式（已按单位归一，不带单位符号），可为 null 表示无可核验数值
 * @param unit   单位，如 "%"、"剂"、"分"，可为空
 * @param window 统计窗口，如 "7d"、"14d"，可为空
 * @param aliases 本指标独有的别称
 */
public record AgentFact(String metric, String label, String value, String unit, String window,
                        List<String> aliases) {

    public AgentFact {
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
    }

    /**
     * 构造一条带数值的事实。
     * <p>
     * <b>不做量纲换算</b>：传进来的 {@code value} 必须已经是答复里会写的那个数。
     * 早先想过"猜"单位——带 % 且不超过 1 就乘 100，但依从率确实可能是 0.8%，
     * 猜错的代价是把一个真实数字改写成另一个数字，正好违背这个类存在的目的。
     * 需要从比例换算的地方显式用 {@link #ratio}。
     *
     * @param value 已是答复口径的数值；null 表示该槽位没有可核验数值
     */
    public static AgentFact of(String metric, String label, Number value, String unit,
                               String window, String... aliases) {
        String safeUnit = unit == null ? "" : unit;
        return new AgentFact(metric, label, value == null ? null : format(value.doubleValue()),
                safeUnit, window, List.of(aliases));
    }

    /**
     * 以 0~1 比例给出、但答复里按百分数表达的值（如 0.82 → 82%）。
     * <p>
     * <b>只在调用方确实持有比例时使用</b>。传入大于 1 的值（说明它已经是百分数）时按原值处理，
     * 不做放大——宁可少换算一次，也不能把 82% 变成 8200%。
     */
    public static AgentFact ratio(String metric, String label, Number value,
                                  String window, String... aliases) {
        if (value == null) {
            // 依从率不可计算时保留标签但不给值：这样"依从率 0%"仍然会被判成归属不一致
            return new AgentFact(metric, label, null, "%", window, List.of(aliases));
        }
        double raw = value.doubleValue();
        return of(metric, label, raw <= 1.0 ? raw * 100 : raw, "%", window, aliases);
    }

    /** 邻近匹配用的全部称呼：中文标签、英文键、独有别称 */
    public List<String> names() {
        Set<String> names = new LinkedHashSet<>();
        if (label != null && !label.isBlank()) {
            names.add(label);
        }
        if (metric != null && !metric.isBlank()) {
            names.add(metric);
        }
        for (String alias : aliases) {
            if (alias != null && !alias.isBlank()) {
                names.add(alias);
            }
        }
        return List.copyOf(names);
    }

    /**
     * 数字是否等于本槽位的值。
     * <p>
     * 用数值比较而不是字符串比较：答复写 {@code 82}、槽位存 {@code 82.0} 时应视为一致；
     * 容差取 0.05，刚好跨过一位小数的舍入边界。
     */
    public boolean matches(String token) {
        if (value == null || token == null) {
            return false;
        }
        if (value.equals(token)) {
            return true;
        }
        try {
            return Math.abs(Double.parseDouble(value) - Double.parseDouble(token)) < 0.05;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * 数值归一：答复里出现的是"82"而不是"82.0"，槽位必须按同一形式存。
     */
    static String format(double value) {
        double rounded = Math.round(value * 10) / 10.0;
        if (rounded == Math.rint(rounded)) {
            return String.valueOf((long) rounded);
        }
        return String.valueOf(rounded);
    }
}
