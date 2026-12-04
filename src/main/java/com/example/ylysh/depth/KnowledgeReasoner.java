package com.example.ylysh.depth;

import com.example.ylysh.kg.CareKnowledgeGraph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 知识图谱上的多跳推理与冲突检测。
 * <p>
 * 现有 {@link CareKnowledgeGraph} 负责"把知识点连成图"，本类负责"沿着图推出结论"：
 * <ul>
 *   <li><b>多跳路径</b>：药 → 类别 → 同类药 → 注意项，回答"这条提醒是怎么推出来的"；</li>
 *   <li><b>重复用药</b>：多种在服药落在同一药理类别；</li>
 *   <li><b>相互作用</b>：在服药物之间存在已收录的风险边；</li>
 *   <li><b>风险叠加</b>：多种药共享同一个注意事项（如都需监测肾功能）；</li>
 *   <li><b>知识缺口</b>：在服药没有标注给药时机。</li>
 * </ul>
 * <b>口径</b>：只在知识库已收录的药品与规则范围内推理。未命中表示"未收录"，
 * 不等于"可以同服"——输出里必须带上这句，不能把沉默当安全。
 */
public final class KnowledgeReasoner {

    /** 最多回溯几跳：再深就变成"万物相关"，没有解释价值 */
    public static final int MAX_DEPTH = 3;

    /** 路径上限，防止大图把响应撑爆 */
    public static final int MAX_PATHS = 80;

    /** 在服药达到这个数量提示多重用药 */
    public static final int POLYPHARMACY_THRESHOLD = 5;

    /** 同一个注意事项被几种在服药共享，视为风险叠加 */
    public static final int STACK_THRESHOLD = 2;

    private KnowledgeReasoner() {
    }

    /** 一条推理路径：from --relation--> to */
    public record Path(String from, String relation, String to, int depth) {

        public Map<String, Object> toMap() {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("from", from);
            item.put("relation", relation);
            item.put("to", to);
            item.put("depth", depth);
            return item;
        }
    }

    /**
     * 一条冲突。
     *
     * @param type  DUPLICATE_THERAPY / INTERACTION / RISK_STACK / KNOWLEDGE_GAP / POLYPHARMACY
     * @param level high / medium / low
     * @param drugs 涉及的在服药物
     */
    public record Conflict(String type, String level, String title, String detail,
                           List<String> drugs, List<Path> path) {

        public Map<String, Object> toMap() {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", type);
            item.put("level", level);
            item.put("title", title);
            item.put("detail", detail);
            item.put("drugs", drugs);
            List<Map<String, Object>> paths = new ArrayList<>();
            for (Path one : path) {
                paths.add(one.toMap());
            }
            item.put("path", paths);
            return item;
        }
    }

    /**
     * 推理结果。
     *
     * @param riskLevel high / medium / low / none
     * @param note      必须随结果一起展示的口径说明
     */
    public record Result(List<Path> paths, List<Conflict> conflicts, String riskLevel,
                         int drugCount, int pathCount, String text, String note) {

        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("drugCount", drugCount);
            data.put("pathCount", pathCount);
            data.put("riskLevel", riskLevel);
            List<Map<String, Object>> conflictMaps = new ArrayList<>();
            for (Conflict conflict : conflicts) {
                conflictMaps.add(conflict.toMap());
            }
            data.put("conflicts", conflictMaps);
            List<Map<String, Object>> pathMaps = new ArrayList<>();
            for (Path path : paths) {
                pathMaps.add(path.toMap());
            }
            data.put("paths", pathMaps);
            data.put("text", text);
            data.put("note", note);
            return data;
        }
    }

    /**
     * 对一组在服药物做多跳推理。
     *
     * @param graph       已构建的知识图谱
     * @param activeDrugs 在服药物通用名，可含别名；无法在图谱中定位的会被记入 note
     */
    public static Result reason(CareKnowledgeGraph.Graph graph, List<String> activeDrugs) {
        String note = "仅在知识库已收录的药品与规则范围内推理；未命中表示未收录，不代表可以同服。";
        if (graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
            return new Result(List.of(), List.of(), "none", 0, 0,
                    "知识图谱为空，暂无法推理。", note);
        }

        Map<String, CareKnowledgeGraph.Node> nodes = new LinkedHashMap<>();
        for (CareKnowledgeGraph.Node node : graph.nodes()) {
            nodes.put(node.key(), node);
        }
        Map<String, List<CareKnowledgeGraph.Edge>> adjacency = new HashMap<>();
        for (CareKnowledgeGraph.Edge edge : graph.edges()) {
            adjacency.computeIfAbsent(edge.source(), key -> new ArrayList<>()).add(edge);
            adjacency.computeIfAbsent(edge.target(), key -> new ArrayList<>()).add(edge);
        }

        List<String> resolved = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        for (String raw : activeDrugs == null ? List.<String>of() : activeDrugs) {
            String key = resolve(graph, nodes, raw);
            if (key == null) {
                if (raw != null && !raw.isBlank()) {
                    unresolved.add(raw.trim());
                }
            } else if (!resolved.contains(key)) {
                resolved.add(key);
            }
        }
        if (!unresolved.isEmpty()) {
            note = note + " 未能在知识库定位：" + String.join("、", unresolved) + "。";
        }
        if (resolved.isEmpty()) {
            return new Result(List.of(), List.of(), "none", 0, 0,
                    "当前在服药物都不在知识库中，暂无法给出推理结论。", note);
        }

        List<Path> paths = collectPaths(adjacency, nodes, resolved);
        List<Conflict> conflicts = new ArrayList<>();
        conflicts.addAll(interactions(adjacency, nodes, resolved));
        conflicts.addAll(duplicateTherapy(adjacency, nodes, resolved));
        conflicts.addAll(riskStack(adjacency, nodes, resolved));
        conflicts.addAll(knowledgeGaps(adjacency, nodes, resolved));
        if (resolved.size() >= POLYPHARMACY_THRESHOLD) {
            List<String> names = labels(nodes, resolved);
            conflicts.add(new Conflict("POLYPHARMACY", "medium", "多重用药",
                    "在服 " + resolved.size() + " 种药物，达到多重用药提示阈值，建议复核用药必要性。",
                    names, List.of()));
        }

        conflicts.sort(Comparator.comparingInt((Conflict c) -> levelRank(c.level()))
                .thenComparing(Conflict::type));
        String riskLevel = conflicts.stream().anyMatch(c -> "high".equals(c.level())) ? "high"
                : conflicts.stream().anyMatch(c -> "medium".equals(c.level())) ? "medium"
                : conflicts.isEmpty() ? "none" : "low";

        String text = buildText(resolved.size(), conflicts, riskLevel);
        return new Result(paths, conflicts, riskLevel, resolved.size(), paths.size(), text, note);
    }

    /** 按通用名定位药物节点：先精确 key，再按标签匹配 */
    private static String resolve(CareKnowledgeGraph.Graph graph,
                                  Map<String, CareKnowledgeGraph.Node> nodes, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String trimmed = name.trim();
        String key = CareKnowledgeGraph.drugKey(trimmed);
        if (nodes.containsKey(key)) {
            return key;
        }
        for (CareKnowledgeGraph.Node node : graph.nodes()) {
            if (CareKnowledgeGraph.TYPE_DRUG.equals(node.type())
                    && node.label() != null && node.label().equals(trimmed)) {
                return node.key();
            }
        }
        return null;
    }

    /** 从每个在服药物出发做有界 BFS，记录到类别/时机/注意项/其他药物的路径 */
    private static List<Path> collectPaths(Map<String, List<CareKnowledgeGraph.Edge>> adjacency,
                                           Map<String, CareKnowledgeGraph.Node> nodes,
                                           List<String> roots) {
        List<Path> paths = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String root : roots) {
            Set<String> visited = new LinkedHashSet<>();
            Deque<Step> queue = new ArrayDeque<>();
            queue.add(new Step(root, 0));
            visited.add(root);
            while (!queue.isEmpty() && paths.size() < MAX_PATHS) {
                Step step = queue.poll();
                if (step.depth() >= MAX_DEPTH) {
                    continue;
                }
                for (CareKnowledgeGraph.Edge edge : adjacency.getOrDefault(step.key(), List.of())) {
                    String next = edge.source().equals(step.key()) ? edge.target() : edge.source();
                    if (visited.contains(next)) {
                        continue;
                    }
                    visited.add(next);
                    CareKnowledgeGraph.Node from = nodes.get(step.key());
                    CareKnowledgeGraph.Node to = nodes.get(next);
                    if (from == null || to == null) {
                        continue;
                    }
                    String signature = from.label() + "|" + edge.relation() + "|" + to.label();
                    int depth = step.depth() + 1;
                    if (seen.add(signature)) {
                        paths.add(new Path(from.label(), edge.relation(), to.label(), depth));
                        if (paths.size() >= MAX_PATHS) {
                            break;
                        }
                    }
                    // 只沿类别/药物继续扩展，注意项与时机是叶子，再走会绕进无关节点
                    if (depth < MAX_DEPTH
                            && (CareKnowledgeGraph.TYPE_CATEGORY.equals(to.type())
                            || CareKnowledgeGraph.TYPE_DRUG.equals(to.type()))) {
                        queue.add(new Step(next, depth));
                    }
                }
            }
        }
        return paths;
    }

    private record Step(String key, int depth) {
    }

    /** 在服药物之间的已收录相互作用 */
    private static List<Conflict> interactions(Map<String, List<CareKnowledgeGraph.Edge>> adjacency,
                                               Map<String, CareKnowledgeGraph.Node> nodes,
                                               List<String> active) {
        List<Conflict> conflicts = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String key : active) {
            for (CareKnowledgeGraph.Edge edge : adjacency.getOrDefault(key, List.of())) {
                if (!CareKnowledgeGraph.REL_INTERACTS.equals(edge.relation())) {
                    continue;
                }
                String other = edge.source().equals(key) ? edge.target() : edge.source();
                boolean otherActive = active.contains(other);
                CareKnowledgeGraph.Node otherNode = nodes.get(other);
                if (otherNode == null) {
                    continue;
                }
                // 对侧是"其他物质"（西柚、造影剂）也算风险，但不要求它在在服清单里
                if (!otherActive && !CareKnowledgeGraph.TYPE_OTHER.equals(otherNode.type())) {
                    continue;
                }
                String signature = key.compareTo(other) < 0 ? key + "|" + other : other + "|" + key;
                if (!seen.add(signature)) {
                    continue;
                }
                String level = edge.weight() >= 3 ? "high" : edge.weight() >= 2 ? "medium" : "low";
                CareKnowledgeGraph.Node self = nodes.get(key);
                List<Path> path = List.of(new Path(
                        self == null ? key : self.label(), CareKnowledgeGraph.REL_INTERACTS,
                        otherNode.label(), 1));
                conflicts.add(new Conflict("INTERACTION", level, "药物相互作用",
                        (edge.detail() == null ? "存在已收录的相互作用" : edge.detail())
                                + "：" + (self == null ? key : self.label()) + " 与 " + otherNode.label() + "。",
                        List.of(self == null ? key : self.label(), otherNode.label()), path));
            }
        }
        return conflicts;
    }

    /** 多种在服药落在同一药理类别 */
    private static List<Conflict> duplicateTherapy(Map<String, List<CareKnowledgeGraph.Edge>> adjacency,
                                                   Map<String, CareKnowledgeGraph.Node> nodes,
                                                   List<String> active) {
        Map<String, List<String>> byCategory = new LinkedHashMap<>();
        for (String key : active) {
            for (CareKnowledgeGraph.Edge edge : adjacency.getOrDefault(key, List.of())) {
                if (!CareKnowledgeGraph.REL_BELONGS_TO.equals(edge.relation())) {
                    continue;
                }
                String category = edge.source().equals(key) ? edge.target() : edge.source();
                byCategory.computeIfAbsent(category, k -> new ArrayList<>()).add(key);
            }
        }
        List<Conflict> conflicts = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : byCategory.entrySet()) {
            if (entry.getValue().size() < 2) {
                continue;
            }
            CareKnowledgeGraph.Node category = nodes.get(entry.getKey());
            List<String> names = labels(nodes, entry.getValue());
            List<Path> path = new ArrayList<>();
            for (String key : entry.getValue()) {
                path.add(new Path(labelOf(nodes, key), CareKnowledgeGraph.REL_BELONGS_TO,
                        category == null ? entry.getKey() : category.label(), 1));
            }
            conflicts.add(new Conflict("DUPLICATE_THERAPY", "medium", "同类药重复",
                    "在服的 " + String.join("、", names) + " 同属「"
                            + (category == null ? entry.getKey() : category.label())
                            + "」类别，存在重复用药或同类叠加风险，建议核对是否为同一治疗目的。",
                    names, path));
        }
        return conflicts;
    }

    /** 多种药共享同一注意事项，提示风险叠加 */
    private static List<Conflict> riskStack(Map<String, List<CareKnowledgeGraph.Edge>> adjacency,
                                            Map<String, CareKnowledgeGraph.Node> nodes,
                                            List<String> active) {
        Map<String, List<String>> byCaution = new LinkedHashMap<>();
        for (String key : active) {
            for (CareKnowledgeGraph.Edge edge : adjacency.getOrDefault(key, List.of())) {
                if (!CareKnowledgeGraph.REL_CAUTION.equals(edge.relation())) {
                    continue;
                }
                String caution = edge.source().equals(key) ? edge.target() : edge.source();
                byCaution.computeIfAbsent(caution, k -> new ArrayList<>()).add(key);
            }
        }
        List<Conflict> conflicts = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : byCaution.entrySet()) {
            if (entry.getValue().size() < STACK_THRESHOLD) {
                continue;
            }
            CareKnowledgeGraph.Node caution = nodes.get(entry.getKey());
            List<String> names = labels(nodes, entry.getValue());
            List<Path> path = new ArrayList<>();
            for (String key : entry.getValue()) {
                path.add(new Path(labelOf(nodes, key), CareKnowledgeGraph.REL_CAUTION,
                        caution == null ? entry.getKey() : caution.label(), 1));
            }
            String detail = caution == null ? null : caution.detail();
            conflicts.add(new Conflict("RISK_STACK", "medium", "风险叠加",
                    "在服的 " + String.join("、", names) + " 都需要注意「"
                            + (caution == null ? entry.getKey() : caution.label())
                            + "」" + (detail == null || detail.isBlank() ? "" : "（" + detail + "）")
                            + "，叠加后需重点监测。",
                    names, path));
        }
        return conflicts;
    }

    /** 在服药缺少给药时机标注：知识不完整，不等于没有要求 */
    private static List<Conflict> knowledgeGaps(Map<String, List<CareKnowledgeGraph.Edge>> adjacency,
                                                Map<String, CareKnowledgeGraph.Node> nodes,
                                                List<String> active) {
        List<Conflict> conflicts = new ArrayList<>();
        for (String key : active) {
            boolean hasTiming = adjacency.getOrDefault(key, List.of()).stream()
                    .anyMatch(edge -> CareKnowledgeGraph.REL_TAKE_AT.equals(edge.relation()));
            if (hasTiming) {
                continue;
            }
            CareKnowledgeGraph.Node node = nodes.get(key);
            String name = node == null ? key : node.label();
            conflicts.add(new Conflict("KNOWLEDGE_GAP", "low", "缺少给药时机",
                    name + " 在知识库中没有给药时机标注，提醒时无法给出空腹/餐后建议，建议人工补充。",
                    List.of(name), List.of()));
        }
        return conflicts;
    }

    private static List<String> labels(Map<String, CareKnowledgeGraph.Node> nodes, List<String> keys) {
        List<String> names = new ArrayList<>();
        for (String key : keys) {
            names.add(labelOf(nodes, key));
        }
        return names;
    }

    /** 节点缺失时退回 key，不让一条脏边把整次推理打断 */
    private static String labelOf(Map<String, CareKnowledgeGraph.Node> nodes, String key) {
        CareKnowledgeGraph.Node node = nodes.get(key);
        return node == null ? key : node.label();
    }

    private static int levelRank(String level) {
        return switch (level == null ? "" : level) {
            case "high" -> 0;
            case "medium" -> 1;
            default -> 2;
        };
    }

    private static String buildText(int drugCount, List<Conflict> conflicts, String riskLevel) {
        if (conflicts.isEmpty()) {
            return "在服 " + drugCount + " 种药物，知识库范围内未发现重复用药、相互作用或风险叠加。"
                    + "这不等于绝对安全：未收录的组合仍需药师复核。";
        }
        long high = conflicts.stream().filter(c -> "high".equals(c.level())).count();
        long medium = conflicts.stream().filter(c -> "medium".equals(c.level())).count();
        return "在服 " + drugCount + " 种药物，推出 " + conflicts.size() + " 条风险（高 "
                + high + " 条、中 " + medium + " 条），综合等级 " + riskLabel(riskLevel)
                + "。每条结论都可展开查看推理路径。";
    }

    private static String riskLabel(String level) {
        return switch (level) {
            case "high" -> "高";
            case "medium" -> "中";
            case "low" -> "低";
            default -> "无";
        };
    }
}
