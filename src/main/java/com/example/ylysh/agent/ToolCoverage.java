package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 工具取数覆盖度：判断模型「该查的都查了没有」。
 * <p>
 * 起因是一次实测：问「今天的照护简报」，模型只调了用药计划、依从率、预警三个工具，
 * 就写出「风险趋势：无风险」——风险分根本没查过。
 * 这正是要拦的那种答复：<b>没查就下结论</b>，而且下的是「无风险」这种最不该猜的结论。
 * <p>
 * 两种判定：
 * <ul>
 *   <li>{@link #missing}：要求整套覆盖（简报这类必须成套的场景）；</li>
 *   <li>{@link #meetsAny}：只要碰到一个就算查过（普通问答，允许模型换工具）。</li>
 * </ul>
 */
public final class ToolCoverage {

    private ToolCoverage() {
    }

    /** 还缺哪些工具没调；required 为空表示不要求，返回空列表 */
    public static List<String> missing(List<String> required, List<String> executed) {
        if (required == null || required.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> done = executed == null
                ? new LinkedHashSet<>() : new LinkedHashSet<>(executed);
        List<String> gap = new ArrayList<>();
        for (String tool : required) {
            if (!done.contains(tool)) {
                gap.add(tool);
            }
        }
        return gap;
    }

    public static boolean coversAll(List<String> required, List<String> executed) {
        return missing(required, executed).isEmpty();
    }

    /** 是否碰到了任意一个（模型换个工具查同一件事是允许的） */
    public static boolean meetsAny(List<String> required, List<String> executed) {
        if (required == null || required.isEmpty() || executed == null || executed.isEmpty()) {
            return false;
        }
        for (String tool : executed) {
            if (required.contains(tool)) {
                return true;
            }
        }
        return false;
    }
}
