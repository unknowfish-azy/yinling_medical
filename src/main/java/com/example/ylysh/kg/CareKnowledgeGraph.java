package com.example.ylysh.kg;

import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.service.DrugInteractionService.InteractionRule;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用药知识图谱：把散落在药品主数据和相互作用规则里的关系，拼成一张可看的图。
 * <p>
 * 不单独建图谱表：节点来自 {@code drug} 主数据（含内置词典兜底），边来自规则库，
 * 都是现成的唯一真相。多存一份 {@code kg_node/kg_edge} 只会多一个「药品改了图没跟着改」的坑。
 * <p>
 * 节点类型：
 * <ul>
 *   <li>{@code DRUG}：药品；</li>
 *   <li>{@code CATEGORY}：药理类别（降压、抗凝…）；</li>
 *   <li>{@code TIMING}：给药时机（餐前/餐后/空腹/随餐/不限）；</li>
 *   <li>{@code CAUTION}：特殊人群（肾功能不全/肝功能不全/高龄）；</li>
 *   <li>{@code OTHER}：规则里出现但不是药品的对象（西柚、造影剂等）。</li>
 * </ul>
 */
public final class CareKnowledgeGraph {

    public static final String TYPE_DRUG = "DRUG";
    public static final String TYPE_CATEGORY = "CATEGORY";
    public static final String TYPE_TIMING = "TIMING";
    public static final String TYPE_CAUTION = "CAUTION";
    public static final String TYPE_OTHER = "OTHER";

    public static final String REL_BELONGS_TO = "BELONGS_TO";
    public static final String REL_TAKE_AT = "TAKE_AT";
    public static final String REL_CAUTION = "CAUTION";
    public static final String REL_INTERACTS = "INTERACTS";

    /** 给药时机的归一顺序，也是图上节点的排列顺序 */
    private static final List<String> TIMING_ORDER = List.of("餐前", "餐后", "空腹", "随餐", "不限", "其他");

    public record Node(String key, String type, String label, String detail, int weight) {
    }

    public record Edge(String source, String target, String relation, String detail, int weight) {
    }

    public record Graph(List<Node> nodes, List<Edge> edges) {
    }

    private CareKnowledgeGraph() {
    }

    /**
     * 构建图谱。
     *
     * @param drugs    药品主数据（通常是 {@code DrugKnowledgeService.all()}）
     * @param rules    相互作用规则
     * @param drugLimit 最多纳入多少种药，按关键性 L1→L3 排序后截断；&lt;=0 表示不限制
     */
    public static Graph build(List<DrugMaster> drugs, List<InteractionRule> rules, int drugLimit) {
        List<DrugMaster> selected = select(drugs, drugLimit);
        // 别名索引基于全量药品：截断只决定「先画哪些药」，不该让「布洛芬」因为没被选中就变成「其他物质」
        Map<String, DrugMaster> allByName = new LinkedHashMap<>();
        Map<String, String> aliasIndex = new LinkedHashMap<>();
        for (DrugMaster drug : drugs == null ? List.<DrugMaster>of() : drugs) {
            String name = drug.getGenericName() == null ? "" : drug.getGenericName().trim();
            if (name.isEmpty()) {
                continue;
            }
            allByName.putIfAbsent(name, drug);
            indexAliases(aliasIndex, name, name);
            indexAliases(aliasIndex, drug.getIngredient(), name);
            if (drug.getAliases() != null) {
                for (String alias : drug.getAliases().split("[,，、/]")) {
                    indexAliases(aliasIndex, alias, name);
                }
            }
        }

        Map<String, Node> nodes = new LinkedHashMap<>();
        Set<String> edgeKeys = new LinkedHashSet<>();
        List<Edge> edges = new ArrayList<>();

        for (DrugMaster drug : selected) {
            addDrug(nodes, edges, edgeKeys, drug);
        }

        // 药—药（或药—食物）风险边：两侧关键词都命中才连，避免把整张图连成一团
        for (InteractionRule rule : rules == null ? List.<InteractionRule>of() : rules) {
            List<String> left = resolveAll(rule.sideA(), aliasIndex);
            List<String> right = resolveAll(rule.sideB(), aliasIndex);
            int weight = switch (rule.level() == null ? "" : rule.level()) {
                case "high" -> 3;
                case "medium" -> 2;
                default -> 1;
            };
            for (String source : left) {
                for (String target : right) {
                    if (source.equals(target)) {
                        continue;
                    }
                    // 对侧的药即使不在主集合里也要补进来，否则「有风险」这条边会指向一个不存在的点
                    addDrug(nodes, edges, edgeKeys, allByName.get(source));
                    addDrug(nodes, edges, edgeKeys, allByName.get(target));
                    addEdge(edges, edgeKeys, drugKey(source), drugKey(target), REL_INTERACTS,
                            rule.category() + "：" + rule.effect(), weight);
                }
            }
            // 一侧是药、另一侧不是药（西柚、造影剂）：连到「其他」节点，仍然是风险提示
            for (String source : left) {
                for (String raw : rule.sideB()) {
                    if (resolve(raw, aliasIndex) != null) {
                        continue;
                    }
                    String key = "other:" + raw;
                    nodes.putIfAbsent(key, new Node(key, TYPE_OTHER, raw, "目录外药物/食物，与药品同服需注意", 1));
                    addEdge(edges, edgeKeys, drugKey(source), key, REL_INTERACTS,
                            rule.category() + "：" + rule.effect(), weight);
                }
            }
            for (String target : right) {
                for (String raw : rule.sideA()) {
                    if (resolve(raw, aliasIndex) != null) {
                        continue;
                    }
                    String key = "other:" + raw;
                    nodes.putIfAbsent(key, new Node(key, TYPE_OTHER, raw, "目录外药物/食物，与药品同服需注意", 1));
                    addEdge(edges, edgeKeys, drugKey(target), key, REL_INTERACTS,
                            rule.category() + "：" + rule.effect(), weight);
                }
            }
        }

        // 度数即节点大小：连着越多的药，越值得先看
        Map<String, Integer> degree = new LinkedHashMap<>();
        for (Edge edge : edges) {
            degree.merge(edge.source(), 1, Integer::sum);
            degree.merge(edge.target(), 1, Integer::sum);
        }
        List<Node> finalNodes = new ArrayList<>();
        for (Node node : nodes.values()) {
            finalNodes.add(new Node(node.key(), node.type(), node.label(), node.detail(),
                    Math.max(1, degree.getOrDefault(node.key(), 0))));
        }
        return new Graph(finalNodes, edges);
    }

    public static String drugKey(String name) {
        return "drug:" + name;
    }

    /** 幂等加入一个药节点及其属性边；相互作用对侧补药时也走这里 */
    private static void addDrug(Map<String, Node> nodes, List<Edge> edges, Set<String> edgeKeys,
                                DrugMaster drug) {
        if (drug == null || drug.getGenericName() == null || drug.getGenericName().isBlank()) {
            return;
        }
        String name = drug.getGenericName().trim();
        String key = drugKey(name);
        if (nodes.containsKey(key)) {
            return;
        }
        String detail = join(" · ", drug.getCategory(), drug.getMealAdvice(),
                "L1".equalsIgnoreCase(drug.getCriticality()) ? "关键药" : null);
        nodes.put(key, new Node(key, TYPE_DRUG, name, detail, 1));

        for (String category : splitCategories(drug.getCategory())) {
            String categoryKey = "cat:" + category;
            nodes.putIfAbsent(categoryKey, new Node(categoryKey, TYPE_CATEGORY, category, "药理类别", 1));
            addEdge(edges, edgeKeys, key, categoryKey, REL_BELONGS_TO, null, 1);
        }
        String timing = canonicalTiming(drug.getMealAdvice());
        if (timing != null) {
            String timingKey = "timing:" + timing;
            nodes.putIfAbsent(timingKey, new Node(timingKey, TYPE_TIMING, timing, "给药时机", 1));
            addEdge(edges, edgeKeys, key, timingKey, REL_TAKE_AT, drug.getMealAdvice(), 1);
        }
        for (Caution caution : cautionsOf(drug)) {
            String cautionKey = "caution:" + caution.label();
            nodes.putIfAbsent(cautionKey, new Node(cautionKey, TYPE_CAUTION, caution.label(),
                    caution.detail(), 1));
            addEdge(edges, edgeKeys, key, cautionKey, REL_CAUTION, caution.note(), 1);
        }
    }

    /** 按关键性优先取药；同关键性按名称，保证多次请求顺序一致 */
    private static List<DrugMaster> select(List<DrugMaster> drugs, int limit) {
        if (drugs == null) {
            return List.of();
        }
        List<DrugMaster> sorted = new ArrayList<>(drugs.stream()
                .filter(d -> d.getGenericName() != null && !d.getGenericName().isBlank())
                .toList());
        sorted.sort((a, b) -> {
            int byRank = Integer.compare(criticalityRank(a.getCriticality()),
                    criticalityRank(b.getCriticality()));
            return byRank != 0 ? byRank : a.getGenericName().compareTo(b.getGenericName());
        });
        return limit > 0 && sorted.size() > limit ? sorted.subList(0, limit) : sorted;
    }

    private static int criticalityRank(String criticality) {
        if (criticality == null) {
            return 3;
        }
        return switch (criticality.toUpperCase()) {
            case "L1" -> 0;
            case "L2" -> 1;
            case "L3" -> 2;
            default -> 3;
        };
    }

    private static void indexAliases(Map<String, String> index, String alias, String name) {
        if (alias == null) {
            return;
        }
        String normalized = DrugCatalog.normalize(alias);
        if (normalized.length() >= 2) {
            index.putIfAbsent(normalized, name);
        }
    }

    private static String resolve(String keyword, Map<String, String> aliasIndex) {
        String normalized = DrugCatalog.normalize(keyword);
        if (normalized.isEmpty()) {
            return null;
        }
        String exact = aliasIndex.get(normalized);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, String> entry : aliasIndex.entrySet()) {
            if (entry.getKey().contains(normalized) || normalized.contains(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static List<String> resolveAll(List<String> keywords, Map<String, String> aliasIndex) {
        List<String> names = new ArrayList<>();
        for (String keyword : keywords == null ? List.<String>of() : keywords) {
            String name = resolve(keyword, aliasIndex);
            if (name != null && !names.contains(name)) {
                names.add(name);
            }
        }
        return names;
    }

    private static void addEdge(List<Edge> edges, Set<String> keys, String source, String target,
                                String relation, String detail, int weight) {
        String key = source + "|" + target + "|" + relation;
        if (!keys.add(key)) {
            return;
        }
        edges.add(new Edge(source, target, relation, detail, weight));
    }

    /** 类别分隔符：半角/全角逗号、顿号、斜杠都算，写死在一处避免图谱与列表各拆一套 */
    private static final String CATEGORY_SEPARATORS = "[,，、/]";

    /**
     * 类别可能是「降压/抗心律失常」，拆开才连得准。
     * <p>
     * 这个方法是<b>唯一</b>的拆分口径：图谱建类别节点、知识库列表出类别 chip、
     * 按类别筛选三处都调它。任何一处自己再写一个 split，就会出现
     * 「chip 有数字、点进去 0 条」这种对不上的账。
     */
    public static List<String> splitCategories(String category) {
        List<String> list = new ArrayList<>();
        if (category == null) {
            return list;
        }
        for (String part : category.split(CATEGORY_SEPARATORS)) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty() && !list.contains(trimmed)) {
                list.add(trimmed);
            }
        }
        return list;
    }

    private static String canonicalTiming(String mealAdvice) {
        if (mealAdvice == null || mealAdvice.isBlank()) {
            return null;
        }
        if (mealAdvice.contains("餐前")) {
            return "餐前";
        }
        if (mealAdvice.contains("餐后") || mealAdvice.contains("餐中")) {
            return "餐后";
        }
        if (mealAdvice.contains("空腹")) {
            return "空腹";
        }
        if (mealAdvice.contains("随餐") || mealAdvice.contains("第一口")) {
            return "随餐";
        }
        if (mealAdvice.contains("不限")) {
            return "不限";
        }
        return "其他";
    }

    public static List<String> timingOrder() {
        return TIMING_ORDER;
    }

    private record Caution(String label, String detail, String note) {
    }

    private static List<Caution> cautionsOf(DrugMaster drug) {
        List<Caution> list = new ArrayList<>();
        if (notBlank(drug.getRenalNote())) {
            list.add(new Caution("肾功能不全", "肾功能不全者需调整剂量", drug.getRenalNote()));
        }
        if (notBlank(drug.getHepaticNote())) {
            list.add(new Caution("肝功能不全", "肝功能不全者需谨慎", drug.getHepaticNote()));
        }
        if (notBlank(drug.getElderlyNote())) {
            list.add(new Caution("高龄", "高龄老人需特别注意", drug.getElderlyNote()));
        }
        return list;
    }

    private static boolean notBlank(String text) {
        return text != null && !text.isBlank();
    }

    private static String join(String separator, String... parts) {
        StringBuilder builder = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.isBlank()) {
                continue;
            }
            if (!builder.isEmpty()) {
                builder.append(separator);
            }
            builder.append(part.trim());
        }
        return builder.toString();
    }
}
