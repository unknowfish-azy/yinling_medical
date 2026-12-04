package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 事实槽位的读写入口。
 * <p>
 * 工具返回值统一是 {@code {summary, data}}，事实槽位放在<b>与 data 平级的 facts 键</b>上：
 * 不塞进 {@code data}，是因为 {@code data} 是对前端与模型的对外契约，加字段会连带改变
 * JSON 体积与既有断言；而 facts 只服务于校验与审计。
 * <p>
 * 约定：{@code facts} 里存 {@link AgentFact} 对象（Jackson 可直接序列化 record），
 * 读取时同时兼容 Map 形式，便于测试用 JSON 构造样本。
 */
public final class AgentFacts {

    /** 结果中的事实键，读写共用同一个常量 */
    public static final String KEY = "facts";

    private AgentFacts() {
    }

    /** 给工具结果挂上事实槽位；facts 为空时原样返回，不在结果里留空数组 */
    public static Map<String, Object> attach(Map<String, Object> result, AgentFact... facts) {
        return attach(result, facts == null ? List.of() : List.of(facts));
    }

    /** 给工具结果挂上事实槽位 */
    public static Map<String, Object> attach(Map<String, Object> result, List<AgentFact> facts) {
        if (result == null || facts == null || facts.isEmpty()) {
            return result;
        }
        result.put(KEY, List.copyOf(facts));
        return result;
    }

    /**
     * 从本轮工具结果里收集事实槽位。
     * <p>
     * 缺 facts 的工具（旧工具、知识库检索、位置轨迹）本来就没有可核验的指标，
     * 这里直接跳过，由 {@link GroundingGuard} 退回"数字存在性"的老口径。
     */
    public static List<AgentFact> collect(Collection<Map<String, Object>> results) {
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        List<AgentFact> facts = new ArrayList<>();
        for (Map<String, Object> result : results) {
            if (result == null) {
                continue;
            }
            Object raw = result.get(KEY);
            if (raw instanceof Collection<?> items) {
                for (Object item : items) {
                    AgentFact fact = read(item);
                    if (fact != null) {
                        facts.add(fact);
                    }
                }
            }
        }
        return facts;
    }

    @SuppressWarnings("unchecked")
    private static AgentFact read(Object item) {
        if (item instanceof AgentFact fact) {
            return fact;
        }
        if (item instanceof Map<?, ?> map) {
            Object metric = map.get("metric");
            Object label = map.get("label");
            if (metric == null && label == null) {
                return null;
            }
            Object value = map.get("value");
            List<String> aliases = new ArrayList<>();
            if (map.get("aliases") instanceof Collection<?> list) {
                for (Object alias : list) {
                    if (alias != null) {
                        aliases.add(String.valueOf(alias));
                    }
                }
            }
            return new AgentFact(
                    metric == null ? String.valueOf(label) : String.valueOf(metric),
                    label == null ? "" : String.valueOf(label),
                    value == null ? null : String.valueOf(value),
                    map.get("unit") == null ? "" : String.valueOf(map.get("unit")),
                    map.get("window") == null ? "" : String.valueOf(map.get("window")),
                    aliases);
        }
        return null;
    }

    /** 紧凑调试视图：只列指标与值，进日志用 */
    public static String describe(List<AgentFact> facts) {
        if (facts == null || facts.isEmpty()) {
            return "";
        }
        Map<String, Object> brief = new LinkedHashMap<>();
        for (AgentFact fact : facts) {
            brief.put(fact.metric(), fact.value() == null ? fact.label() : fact.value() + fact.unit());
        }
        return brief.toString();
    }
}
