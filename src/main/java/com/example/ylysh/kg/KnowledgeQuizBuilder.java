package com.example.ylysh.kg;

import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.service.DrugInteractionService.InteractionRule;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 用药知识测评题：从药品主数据与相互作用规则里「就地出题」。
 * <p>
 * 三道硬约束：
 * <ol>
 *   <li><b>答案必须能从数据推出来</b>——不给药物编造说明书之外的说法，
 *       某个药没有肾功能提示就不出这道题，而不是拿别的药的话术顶上；</li>
 *   <li><b>同一 key 每次都算出同一道题</b>——题目键是 {@code 维度:药名}，
 *       提交答案时服务端重新生成同一道题判分，不依赖客户端回传正确答案；</li>
 *   <li><b>干扰项用固定种子洗牌</b>——同一道题的选项顺序稳定，
 *       不会靠「换个选项再试一次」蒙对。</li>
 * </ol>
 * <p>
 * 性能约定：归一化匹配是最贵的操作（正则 + 全角半角 + 别名表），
 * 所以 {@link Context#prepare} 只做一次「规则两侧 → 药品名」的解析并建冲突索引，
 * 出题与判分全部复用；不要在循环里重新调 {@code DrugCatalog.normalize}。
 */
public final class KnowledgeQuizBuilder {

    /** 特殊人群选项，固定四选一 */
    private static final List<String> SPECIAL_OPTIONS =
            List.of("肾功能不全者", "肝功能不全者", "高龄老人", "无特殊限制");

    public record Question(String key, KnowledgeDimension dimension, String drug, String question,
                           List<String> options, String answer, String explain) {
    }

    /** 一次出题/判分会用到的全部预计算结果，同一轮内复用 */
    public static final class Context {
        private final List<DrugMaster> sorted;
        private final List<String> names;
        private final List<String> categories;
        /** 原始规则，与 sides 下标对齐，出题时取 category/effect/advice */
        private final List<InteractionRule> rules;
        /** 每条规则解析后的两侧药品名 */
        private final List<RuleSides> sides;
        /** 药名 → 与它有相互作用的药名并集（含自己），干扰项要避开 */
        private final Map<String, Set<String>> conflicts;

        private Context(List<DrugMaster> sorted, List<String> names, List<String> categories,
                        List<InteractionRule> rules, List<RuleSides> sides,
                        Map<String, Set<String>> conflicts) {
            this.sorted = sorted;
            this.names = names;
            this.categories = categories;
            this.rules = rules;
            this.sides = sides;
            this.conflicts = conflicts;
        }

        private record RuleSides(List<String> left, List<String> right) {
        }
    }

    private KnowledgeQuizBuilder() {
    }

    /** 预计算：规则侧解析、类别并集、冲突索引。一次请求只做一遍。 */
    public static Context prepare(List<DrugMaster> drugs, List<InteractionRule> rules) {
        List<DrugMaster> sorted = sortedDrugs(drugs);
        Set<String> categorySet = new LinkedHashSet<>();
        List<String> names = new ArrayList<>();
        // 药名归一化结果缓存：同一个名字会被几十条规则反复用到，只算一次
        Map<String, String> normalizedCache = new HashMap<>();
        for (DrugMaster drug : sorted) {
            String name = drug.getGenericName().trim();
            names.add(name);
            normalizedCache.computeIfAbsent(name, DrugCatalog::normalize);
            categorySet.addAll(categoriesOf(drug));
        }

        List<Context.RuleSides> sides = new ArrayList<>();
        Map<String, Set<String>> conflicts = new LinkedHashMap<>();
        List<InteractionRule> ruleList = rules == null ? List.of() : rules;
        for (InteractionRule rule : ruleList) {
            List<String> left = resolveSide(rule.sideA(), names, normalizedCache);
                List<String> right = resolveSide(rule.sideB(), names, normalizedCache);
            sides.add(new Context.RuleSides(left, right));
            if (left.isEmpty() || right.isEmpty()) {
                continue;
            }
            // 规则里出现过的药，把这条规则两侧的名字都记成「冲突集」
            Set<String> both = new LinkedHashSet<>(left);
            both.addAll(right);
            for (String name : both) {
                conflicts.computeIfAbsent(name, k -> new HashSet<>()).addAll(both);
            }
        }
        return new Context(sorted, names, List.copyOf(categorySet), ruleList, sides, conflicts);
    }

    /**
     * 生成测评题。按维度轮流取题（时机 → 分类 → 特殊人群 → 相互作用），
     * 避免 8 道题全在问「饭前还是饭后」。
     * <p>
     * 固定从每个维度的第 0 题开始，同一份数据永远出同一组题（测试与回归依赖这一点）；
     * 「换一组」想换题目由调用方传 {@code rotation} 做桶内轮转。
     */
    public static List<Question> build(List<DrugMaster> drugs, List<InteractionRule> rules, int size) {
        return build(drugs, rules, size, 0);
    }

    /** 带轮转的出题：rotation 让每个维度桶从不同下标开始取，一轮与一轮不完全相同 */
    public static List<Question> build(List<DrugMaster> drugs, List<InteractionRule> rules,
                                       int size, int rotation) {
        return build(drugs, rules, size, rotation, null, Set.of());
    }

    /** 只考某一维度（用于「专项补弱」）；dimension 传 null 表示四个维度都考 */
    public static List<Question> build(List<DrugMaster> drugs, List<InteractionRule> rules,
                                       int size, int rotation, KnowledgeDimension dimension) {
        return build(drugs, rules, size, rotation, dimension, Set.of());
    }

    /**
     * 完整出题入口。
     * <p>
     * 相比旧实现的三个硬约束：
     * <ol>
     *   <li><b>同一轮不重复</b>——旧实现轮转到桶尾会重复出同一道题，
     *       一页里出现两道一模一样的题会让人以为系统坏了；</li>
     *   <li><b>优先避开上一轮</b>——「换一组」时传上一轮的题目键，
     *       只要剩余题目够用就不重复；不够用时才允许复用，保证题量不打折；</li>
     *   <li><b>维度可筛选</b>——补弱时只出最薄弱的那一类，而不是继续均摊。</li>
     * </ol>
     */
    public static List<Question> build(List<DrugMaster> drugs, List<InteractionRule> rules,
                                       int size, int rotation, KnowledgeDimension dimension,
                                       Set<String> excludeKeys) {
        int limit = size <= 0 ? 8 : size;
        Context ctx = prepare(drugs, rules);
        List<List<Question>> buckets = new ArrayList<>();
        buckets.add(new ArrayList<>());
        buckets.add(new ArrayList<>());
        buckets.add(new ArrayList<>());
        buckets.add(new ArrayList<>());

        for (DrugMaster drug : ctx.sorted) {
            String name = drug.getGenericName().trim();
            timingQuestion(drug).ifPresent(q -> buckets.get(0).add(q));
            categoryQuestion(drug, ctx.categories).ifPresent(q -> buckets.get(1).add(q));
            specialQuestion(drug).ifPresent(q -> buckets.get(2).add(q));
            interactionQuestion(ctx, name).ifPresent(q -> buckets.get(3).add(q));
        }

        List<List<Question>> selected = dimension == null
                ? buckets
                : List.of(buckets.get(dimension.ordinal()));

        // 排除上一轮后题量还够，就严格不重复；不够就退回全量，别让一轮题变少
        Set<String> excluded = excludeKeys == null ? Set.of() : excludeKeys;
        long remaining = selected.stream()
                .flatMap(List::stream)
                .filter(q -> !excluded.contains(q.key()))
                .count();
        boolean useExclude = remaining >= limit;

        List<Question> result = new ArrayList<>();
        Set<String> used = new HashSet<>();
        int round = 0;
        while (result.size() < limit) {
            boolean added = false;
            for (List<Question> bucket : selected) {
                if (bucket.isEmpty()) {
                    continue;
                }
                // 轮转起点：rotation=0 时等价于旧实现（按顺序取）
                int idx = Math.floorMod(round + Math.max(rotation, 0), bucket.size());
                Question picked = pickUnused(bucket, idx, used, useExclude ? excluded : Set.of());
                if (picked == null) {
                    continue;
                }
                used.add(picked.key());
                result.add(picked);
                added = true;
                if (result.size() >= limit) {
                    break;
                }
            }
            if (!added) {
                break;
            }
            round++;
        }
        return result;
    }

    /** 从桶里从 idx 开始找一道本轮没用过（且不在排除集里）的题 */
    private static Question pickUnused(List<Question> bucket, int idx, Set<String> used,
                                       Set<String> excluded) {
        for (int step = 0; step < bucket.size(); step++) {
            Question candidate = bucket.get((idx + step) % bucket.size());
            if (!used.contains(candidate.key()) && !excluded.contains(candidate.key())) {
                return candidate;
            }
        }
        return null;
    }

    /** 每次出题给一个随机轮转，让「换一组」真的换题 */
    public static int randomRotation() {
        return ThreadLocalRandom.current().nextInt(0, 64);
    }

    /** 按题目键重新生成同一道题，用于判分 */
    public static Optional<Question> byKey(String key, List<DrugMaster> drugs,
                                           List<InteractionRule> rules) {
        return byKey(key, prepare(drugs, rules));
    }

    /** 判分用：复用调用方准备好的 {@link Context}，一份答案列表只预计算一次 */
    public static Optional<Question> byKey(String key, Context ctx) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        int split = key.indexOf(':');
        if (split <= 0) {
            return Optional.empty();
        }
        String dimensionName = key.substring(0, split);
        String drugName = key.substring(split + 1);
        KnowledgeDimension dimension = KnowledgeDimension.of(dimensionName);
        if (dimension == null) {
            return Optional.empty();
        }
        Optional<DrugMaster> drug = ctx.sorted.stream()
                .filter(d -> d.getGenericName() != null && d.getGenericName().trim().equals(drugName))
                .findFirst();
        if (drug.isEmpty()) {
            return Optional.empty();
        }
        return switch (dimension) {
            case TIMING -> timingQuestion(drug.get());
            case CATEGORY -> categoryQuestion(drug.get(), ctx.categories);
            case SPECIAL -> specialQuestion(drug.get());
            case INTERACTION -> interactionQuestion(ctx, drugName);
        };
    }

    private static Optional<Question> timingQuestion(DrugMaster drug) {
        String name = drug.getGenericName().trim();
        String advice = drug.getMealAdvice();
        if (advice == null || advice.isBlank()) {
            return Optional.empty();
        }
        String correct = canonicalTiming(advice);
        List<String> options = distractors(CareKnowledgeGraph.timingOrder(), correct, 3, seed("TIMING", name));
        options.add(correct);
        return Optional.of(new Question(key(KnowledgeDimension.TIMING, name), KnowledgeDimension.TIMING,
                name, "关于「" + name + "」，说明书的服用时机是？",
                sortOptions(options, seed("TIMING_ORDER", name)), correct, advice));
    }

    private static Optional<Question> categoryQuestion(DrugMaster drug, List<String> allCategories) {
        String name = drug.getGenericName().trim();
        List<String> own = categoriesOf(drug);
        if (own.isEmpty()) {
            return Optional.empty();
        }
        String correct = own.get(0);
        List<String> pool = new ArrayList<>(allCategories);
        pool.removeAll(own);
        List<String> options = distractors(pool, correct, 3, seed("CATEGORY", name));
        options.add(correct);
        return Optional.of(new Question(key(KnowledgeDimension.CATEGORY, name), KnowledgeDimension.CATEGORY,
                name, "「" + name + "」属于哪一类药物？",
                sortOptions(options, seed("CATEGORY_ORDER", name)), correct,
                name + " 属于 " + String.join("、", own)));
    }

    private static Optional<Question> specialQuestion(DrugMaster drug) {
        String name = drug.getGenericName().trim();
        String correct = null;
        String explain = null;
        if (notBlank(drug.getRenalNote())) {
            correct = "肾功能不全者";
            explain = drug.getRenalNote();
        } else if (notBlank(drug.getHepaticNote())) {
            correct = "肝功能不全者";
            explain = drug.getHepaticNote();
        } else if (notBlank(drug.getElderlyNote())) {
            correct = "高龄老人";
            explain = drug.getElderlyNote();
        }
        if (correct == null) {
            return Optional.empty();
        }
        List<String> options = distractors(SPECIAL_OPTIONS, correct, 3, seed("SPECIAL", name));
        options.add(correct);
        return Optional.of(new Question(key(KnowledgeDimension.SPECIAL, name), KnowledgeDimension.SPECIAL,
                name, "服用「" + name + "」时，哪类人群需要特别谨慎？",
                sortOptions(options, seed("SPECIAL_ORDER", name)), correct, explain));
    }

    private static Optional<Question> interactionQuestion(Context ctx, String drugName) {
        for (int i = 0; i < ctx.sides.size(); i++) {
            List<String> left = ctx.sides.get(i).left();
            List<String> right = ctx.sides.get(i).right();
            String counterpart = null;
            if (left.contains(drugName)) {
                counterpart = right.stream().filter(n -> !n.equals(drugName)).findFirst().orElse(null);
            } else if (right.contains(drugName)) {
                counterpart = left.stream().filter(n -> !n.equals(drugName)).findFirst().orElse(null);
            }
            if (counterpart == null) {
                continue;
            }
            // 干扰项要排除「和这个药本来就有相互作用」的药，否则四个选项里有俩算对
            List<String> pool = new ArrayList<>(ctx.names);
            pool.removeAll(ctx.conflicts.getOrDefault(drugName, Set.of()));
            List<String> options = distractors(pool, counterpart, 3, seed("INTERACTION", drugName));
            if (options.size() < 3) {
                continue;
            }
            options.add(counterpart);
            InteractionRule rule = ctx.rules.get(i);
            return Optional.of(new Question(key(KnowledgeDimension.INTERACTION, drugName),
                    KnowledgeDimension.INTERACTION, drugName,
                    "「" + drugName + "」与下列哪种药同服要警惕「" + rule.category() + "」？",
                    sortOptions(options, seed("INTERACTION_ORDER", drugName)), counterpart,
                    rule.effect() + " 处置：" + rule.advice()));
        }
        return Optional.empty();
    }

    /** 规则里的关键词是「拜阿司匹灵」这类写法，先归一到目录里的通用名再用 */
    private static List<String> resolveSide(List<String> keywords, List<String> drugNames,
                                            Map<String, String> normalizedCache) {
        List<String> names = new ArrayList<>();
        for (String keyword : keywords == null ? List.<String>of() : keywords) {
            String normalized = DrugCatalog.normalize(keyword);
            if (normalized.isEmpty()) {
                continue;
            }
            for (String name : drugNames) {
                String candidate = normalizedCache.computeIfAbsent(name, DrugCatalog::normalize);
                if (candidate.isEmpty()) {
                    continue;
                }
                if (candidate.equals(normalized) || candidate.contains(normalized)
                        || normalized.contains(candidate)) {
                    if (!names.contains(name)) {
                        names.add(name);
                    }
                }
            }
        }
        return names;
    }

    private static List<String> distractors(List<String> pool, String correct, int count, long seed) {
        List<String> candidates = pool.stream()
                .filter(item -> item != null && !item.isBlank() && !item.equals(correct))
                .distinct()
                .sorted()
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        java.util.Collections.shuffle(candidates, new Random(seed));
        return new ArrayList<>(candidates.subList(0, Math.min(count, candidates.size())));
    }

    /** 选项顺序也按题目固定，避免每次刷新位置都变 */
    private static List<String> sortOptions(List<String> options, long seed) {
        List<String> copy = new ArrayList<>(options);
        java.util.Collections.sort(copy, Comparator.naturalOrder());
        java.util.Collections.rotate(copy, (int) Math.floorMod(seed, copy.size()));
        return copy;
    }

    private static List<DrugMaster> sortedDrugs(List<DrugMaster> drugs) {
        if (drugs == null) {
            return List.of();
        }
        List<DrugMaster> list = new ArrayList<>(drugs.stream()
                .filter(d -> d.getGenericName() != null && !d.getGenericName().isBlank())
                .toList());
        list.sort(Comparator.comparing((DrugMaster d) -> rank(d.getCriticality()))
                .thenComparing(d -> d.getGenericName()));
        return list;
    }

    private static int rank(String criticality) {
        if (criticality == null) {
            return 3;
        }
        return switch (criticality.toUpperCase(Locale.ROOT)) {
            case "L1" -> 0;
            case "L2" -> 1;
            case "L3" -> 2;
            default -> 3;
        };
    }

    private static List<String> categoriesOf(DrugMaster drug) {
        List<String> list = new ArrayList<>();
        if (drug.getCategory() == null) {
            return list;
        }
        for (String part : drug.getCategory().split("[/、,]")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty() && !list.contains(trimmed)) {
                list.add(trimmed);
            }
        }
        return list;
    }

    private static String canonicalTiming(String advice) {
        if (advice == null || advice.isBlank()) {
            return "其他";
        }
        if (advice.contains("餐前")) {
            return "餐前";
        }
        if (advice.contains("餐后") || advice.contains("餐中")) {
            return "餐后";
        }
        if (advice.contains("空腹")) {
            return "空腹";
        }
        if (advice.contains("随餐") || advice.contains("第一口")) {
            return "随餐";
        }
        if (advice.contains("不限")) {
            return "不限";
        }
        return "其他";
    }

    private static String key(KnowledgeDimension dimension, String drug) {
        return dimension.name() + ":" + drug;
    }

    private static long seed(String salt, String drug) {
        return (salt + "|" + drug).hashCode();
    }

    private static boolean notBlank(String text) {
        return text != null && !text.isBlank();
    }
}
