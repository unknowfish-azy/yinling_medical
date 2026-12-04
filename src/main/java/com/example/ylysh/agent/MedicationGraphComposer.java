package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把「这位老人当前在服什么药、哪两种有冲突」拼成一张可以直接画出来的关系图。
 * <p>
 * 数据只来自 {@link com.example.ylysh.service.DrugInteractionService#safetyView(Long)}：
 * 在服清单与冲突对都由它按同一份规则算好，这里只做形状转换，
 * 不重新判断冲突、也不新存任何结论，避免出现「图上的红线和列表里的冲突不一致」。
 * <p>
 * 输出与 {@code /api/kg/graph} 保持同一套节点/边字段（key/type/label/detail/weight/level），
 * 前端可以复用同一个渲染器。
 */
public final class MedicationGraphComposer {

    public static final String TYPE_ELDER = "ELDER";
    public static final String TYPE_DRUG = "DRUG";
    public static final String REL_TAKES = "TAKES";
    public static final String REL_INTERACTS = "INTERACTS";

    private MedicationGraphComposer() {
    }

    /**
     * @param elderName  老人姓名，作为图中心节点
     * @param safetyView {@code DrugInteractionService#safetyView} 的结果
     * @return 图数据；没有在服药物时返回 {@code null}（不画一张只有中心点的空图）
     */
    public static Map<String, Object> compose(String elderName, Map<String, Object> safetyView) {
        if (safetyView == null) {
            return null;
        }
        List<Map<String, Object>> plans = rows(safetyView.get("activePlans"));
        if (plans.isEmpty()) {
            return null;
        }

        String centerKey = "elder:current";
        // 同名药可能有多条计划（早晚各一次），图上一个节点就够，时间合并展示
        Map<String, Map<String, Object>> drugNodes = new LinkedHashMap<>();
        Map<String, Set<String>> drugTimes = new LinkedHashMap<>();
        for (Map<String, Object> plan : plans) {
            String name = text(plan.get("medicineName"));
            if (name.isEmpty()) {
                continue;
            }
            String key = "drug:" + name;
            drugNodes.computeIfAbsent(key, k -> drugNode(key, name, plan));
            String time = text(plan.get("remindTime"));
            if (!time.isEmpty()) {
                drugTimes.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(time);
            }
        }
        if (drugNodes.isEmpty()) {
            return null;
        }

        List<Map<String, Object>> nodes = new ArrayList<>();
        nodes.add(elderNode(centerKey, elderName, drugNodes.size()));

        List<Map<String, Object>> links = new ArrayList<>();
        int criticalCount = 0;
        for (Map<String, Object> node : drugNodes.values()) {
            String key = String.valueOf(node.get("key"));
            Set<String> times = drugTimes.get(key);
            if (times != null && !times.isEmpty()) {
                node.put("detail", node.get("detail") + " · " + String.join("、", times));
            }
            if ("critical".equals(node.get("level"))) {
                criticalCount++;
            }
            nodes.add(node);
            links.add(link(centerKey, key, REL_TAKES, "在服", "normal"));
        }

        int highCount = 0;
        int edgeCount = 0;
        for (Map<String, Object> conflict : rows(safetyView.get("conflicts"))) {
            String[] pair = splitPair(text(conflict.get("pair")));
            if (pair == null) {
                continue;
            }
            String left = "drug:" + pair[0];
            String right = "drug:" + pair[1];
            // 同一成分的两条计划合并成一个节点后，冲突边会退化成自环，跳过不画
            if (left.equals(right) || !drugNodes.containsKey(left) || !drugNodes.containsKey(right)) {
                continue;
            }
            boolean high = "high".equals(text(conflict.get("level")));
            if (high) {
                highCount++;
            }
            Map<String, Object> edge = link(left, right, REL_INTERACTS,
                    text(conflict.get("category")), high ? "high" : "watch");
            edge.put("effect", text(conflict.get("effect")));
            edge.put("advice", text(conflict.get("advice")));
            links.add(edge);
            edgeCount++;
            markConflict(drugNodes.get(left), drugNodes.get(right), high);
        }

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("drugCount", drugNodes.size());
        stats.put("conflictCount", edgeCount);
        stats.put("highCount", highCount);
        stats.put("criticalCount", criticalCount);

        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("center", centerKey);
        graph.put("elderName", elderName == null ? "" : elderName);
        graph.put("nodes", nodes);
        graph.put("links", links);
        graph.put("stats", stats);
        return graph;
    }

    private static Map<String, Object> elderNode(String key, String elderName, int drugCount) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("key", key);
        node.put("type", TYPE_ELDER);
        node.put("label", elderName == null || elderName.isBlank() ? "当前老人" : elderName);
        node.put("detail", "在服 " + drugCount + " 种药物");
        node.put("weight", 34);
        node.put("level", "normal");
        return node;
    }

    private static Map<String, Object> drugNode(String key, String name, Map<String, Object> plan) {
        String criticality = text(plan.get("criticality"));
        String mealAdvice = text(plan.get("mealAdvice"));
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("key", key);
        node.put("type", TYPE_DRUG);
        node.put("label", name);
        node.put("detail", criticalityLabel(criticality)
                + (mealAdvice.isEmpty() ? "" : " · " + mealAdvice)
                + (text(plan.get("dosage")).isEmpty() ? "" : " · " + text(plan.get("dosage"))));
        node.put("weight", weightOf(criticality));
        node.put("level", switch (criticality) {
            case "L1" -> "critical";
            case "L2" -> "watch";
            default -> "normal";
        });
        node.put("criticality", criticality);
        node.put("ingredient", text(plan.get("ingredient")));
        return node;
    }

    /** 冲突双方都标红点，方便在图上直接找到"哪两种药不能一起吃" */
    private static void markConflict(Map<String, Object> left, Map<String, Object> right, boolean high) {
        for (Map<String, Object> node : List.of(left, right)) {
            if (node == null) {
                continue;
            }
            node.put("hasConflict", true);
            if (high) {
                node.put("level", "high");
            } else if (!"high".equals(node.get("level"))) {
                node.put("level", "watch");
            }
        }
    }

    private static Map<String, Object> link(String source, String target, String relation,
                                           String label, String level) {
        Map<String, Object> edge = new LinkedHashMap<>();
        edge.put("source", source);
        edge.put("target", target);
        edge.put("relation", relation);
        edge.put("label", label);
        edge.put("level", level);
        return edge;
    }

    /** 规则里的 pair 形如「阿司匹林 + 华法林」，拆不出两味药就不画边 */
    private static String[] splitPair(String pair) {
        if (pair.isEmpty()) {
            return null;
        }
        int index = pair.indexOf(" + ");
        if (index <= 0 || index + 3 >= pair.length()) {
            return null;
        }
        String left = pair.substring(0, index).trim();
        String right = pair.substring(index + 3).trim();
        if (left.isEmpty() || right.isEmpty()) {
            return null;
        }
        return new String[]{left, right};
    }

    private static int weightOf(String criticality) {
        return switch (criticality) {
            case "L1" -> 18;
            case "L2" -> 13;
            default -> 9;
        };
    }

    private static String criticalityLabel(String criticality) {
        return switch (criticality) {
            case "L1" -> "L1 关键药";
            case "L2" -> "L2 需关注";
            default -> criticality.isEmpty() ? "常规药" : criticality;
        };
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                rows.add((Map<String, Object>) map);
            }
        }
        return rows;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
