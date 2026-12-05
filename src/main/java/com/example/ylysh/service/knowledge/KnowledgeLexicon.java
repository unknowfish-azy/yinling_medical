package com.example.ylysh.service.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 可维护词表（方案 D）：把口语同义词与实体别名从代码里挪到
 * {@code knowledge/knowledge-lexicon.json}，运营可改、可评审、可回滚。
 * <p>
 * 兼容策略：内置词表（{@code CareKnowledgeService.SYNONYMS} 与标题前缀启发式）继续保留，
 * 外部词表只做"叠加/覆盖"，文件缺失或格式错误时自动退回内置词表，不影响检索可用性。
 * <p>
 * 校验规则：词条为空、权重越界、实体重名都会跳过并记录告警，不因一条坏数据拖垮整张词表。
 */
@Slf4j
public final class KnowledgeLexicon {

    /** 实体未显式配置权重时的默认值，与标题前缀启发式保持一致 */
    public static final int DEFAULT_ENTITY_WEIGHT = 16;
    /** 权重上限：超过它就会盖过标签与全文匹配，等于把排序写死 */
    public static final int MAX_ENTITY_WEIGHT = 32;
    /** 属性加权上限：属性只做"同一实体内的细节区分"，不能压过实体本身 */
    public static final int MAX_ATTRIBUTE_BONUS = 12;
    /** 参与"器械优先"分流的实体分类 */
    private static final Set<String> TUBE_CATEGORIES = Set.of("管路", "造口");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record EntityRule(String name, List<String> aliases, int weight,
                             String category, String scenario,
                             Map<String, String> attributes, List<String> related) {

        boolean matchesQuery(String query) {
            return aliases.stream().anyMatch(query::contains);
        }

        boolean matchesTitle(String title) {
            if (title.contains(name)) {
                return true;
            }
            return aliases.stream().anyMatch(title::contains);
        }
    }

    /**
     * 术语标准化映射：把一个概念的标准词、常见别名和相关词收在一起。
     * <p>
     * 用途有两个：查询命中任一别名时，把同概念的其他说法一起带出来做召回；
     * 条目侧按标签反查概念，生成该条目自己的扩展关键词集合。这样「褥疮 / 压疮 /
     * 压力性损伤」不会再被当成三个不同主题。
     */
    public record ConceptRule(String term, List<String> aliases, List<String> related,
                              String category) {

        boolean matches(String text) {
            return containsEither(text, term) || aliases.stream().anyMatch(alias -> containsEither(text, alias));
        }

        boolean matchesTag(String tag) {
            return tag.contains(term) || term.contains(tag)
                    || aliases.stream().anyMatch(alias -> tag.contains(alias) || alias.contains(tag));
        }

        private static boolean containsEither(String text, String word) {
            return text != null && word != null && word.length() >= 2 && text.contains(word);
        }
    }

    private final String version;
    private final Map<String, List<String>> synonyms;
    private final List<EntityRule> entities;
    private final List<ConceptRule> concepts;
    private final Map<String, Integer> attributeWeights;
    /** 单字属性词复核白名单：单字泛化风险高，只允许经评审确认的词 */
    private final Set<String> singleCharAllow;
    private final int singleCharMaxWeight;
    private final List<String> warnings;

    private KnowledgeLexicon(String version, Map<String, List<String>> synonyms,
                             List<EntityRule> entities, List<ConceptRule> concepts,
                             Map<String, Integer> attributeWeights,
                             Set<String> singleCharAllow, int singleCharMaxWeight,
                             List<String> warnings) {
        this.version = version;
        this.synonyms = Collections.unmodifiableMap(synonyms);
        this.entities = Collections.unmodifiableList(entities);
        this.concepts = Collections.unmodifiableList(concepts);
        this.attributeWeights = Collections.unmodifiableMap(attributeWeights);
        this.singleCharAllow = Collections.unmodifiableSet(singleCharAllow);
        this.singleCharMaxWeight = singleCharMaxWeight;
        this.warnings = Collections.unmodifiableList(warnings);
    }

    /** 内置兜底：没有任何外部词条，行为与升级前完全一致 */
    public static KnowledgeLexicon defaults() {
        return new KnowledgeLexicon("builtin", Map.of(), List.of(), List.of(), Map.of(),
                Set.of(), 6, List.of());
    }

    /** 从 classpath:/文件加载；任何异常都退回内置词表，保证检索不中断 */
    public static KnowledgeLexicon load(String location) {
        Resource resource = resolve(location);
        if (resource == null || !resource.exists()) {
            log.warn("知识词表不存在，使用内置词表：{}", location);
            return defaults();
        }
        try (InputStream input = resource.getInputStream()) {
            KnowledgeLexicon lexicon = parse(MAPPER.readTree(input));
            for (String warning : lexicon.warnings()) {
                log.warn("知识词表告警：{}", warning);
            }
            log.info("知识词表加载完成：version={} 同义词={} 术语={} 实体={}",
                    lexicon.version(), lexicon.synonyms().size(),
                    lexicon.concepts().size(), lexicon.entities().size());
            return lexicon;
        } catch (Exception e) {
            log.warn("知识词表解析失败，回退内置词表：{}", e.getMessage());
            return defaults();
        }
    }

    /** 解析 JSON，供加载与单测共用 */
    public static KnowledgeLexicon parse(JsonNode root) {
        List<String> warnings = new ArrayList<>();
        String version = root.path("version").asText("external");

        Map<String, List<String>> synonyms = new LinkedHashMap<>();
        JsonNode synonymNode = root.path("synonyms");
        if (synonymNode.isObject()) {
            synonymNode.fields().forEachRemaining(entry -> {
                String key = entry.getKey() == null ? "" : entry.getKey().trim();
                if (key.isEmpty()) {
                    warnings.add("同义词键为空，已跳过");
                    return;
                }
                List<String> values = new ArrayList<>();
                for (JsonNode item : entry.getValue()) {
                    String text = item.asText("").trim();
                    if (!text.isEmpty() && !values.contains(text)) {
                        values.add(text);
                    }
                }
                if (values.isEmpty()) {
                    warnings.add("同义词「" + key + "」没有有效映射，已跳过");
                    return;
                }
                synonyms.put(key, values);
            });
        }

        List<EntityRule> entities = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        JsonNode entityNode = root.path("entities");
        if (entityNode.isArray()) {
            for (JsonNode item : entityNode) {
                String name = item.path("name").asText("").trim();
                if (name.isEmpty()) {
                    warnings.add("实体缺少 name，已跳过");
                    continue;
                }
                if (!names.add(name)) {
                    warnings.add("实体重复「" + name + "」，保留首条");
                    continue;
                }
                List<String> aliases = new ArrayList<>();
                aliases.add(name);
                for (JsonNode alias : item.path("aliases")) {
                    String text = alias.asText("").trim();
                    if (!text.isEmpty() && !aliases.contains(text)) {
                        aliases.add(text);
                    }
                }
                int weight = item.path("weight").asInt(DEFAULT_ENTITY_WEIGHT);
                if (weight <= 0) {
                    warnings.add("实体「" + name + "」权重非法，使用默认值");
                    weight = DEFAULT_ENTITY_WEIGHT;
                }
                if (weight > MAX_ENTITY_WEIGHT) {
                    warnings.add("实体「" + name + "」权重 " + weight + " 超过上限，已收敛为 " + MAX_ENTITY_WEIGHT);
                    weight = MAX_ENTITY_WEIGHT;
                }
                String category = item.path("category").asText("").trim();
                String scenario = item.path("scenario").asText("").trim();
                Map<String, String> attributes = new LinkedHashMap<>();
                item.path("attributes").fields().forEachRemaining(field -> {
                    String key = field.getKey() == null ? "" : field.getKey().trim();
                    String value = field.getValue().asText("").trim();
                    if (!key.isEmpty() && !value.isEmpty()) {
                        attributes.put(key, value);
                    }
                });
                List<String> related = new ArrayList<>();
                for (JsonNode relation : item.path("related")) {
                    String text = relation.asText("").trim();
                    if (!text.isEmpty() && !related.contains(text)) {
                        related.add(text);
                    }
                }
                entities.add(new EntityRule(name, Collections.unmodifiableList(aliases), weight,
                        category, scenario, Collections.unmodifiableMap(attributes),
                        Collections.unmodifiableList(related)));
            }
        }
        // 术语标准化映射：term 必填，aliases/related 去重后保留
        List<ConceptRule> concepts = new ArrayList<>();
        Set<String> conceptTerms = new LinkedHashSet<>();
        JsonNode conceptNode = root.path("concepts");
        if (conceptNode.isArray()) {
            for (JsonNode item : conceptNode) {
                String term = item.path("term").asText("").trim();
                if (term.isEmpty() || !conceptTerms.add(term)) {
                    if (!term.isEmpty()) {
                        warnings.add("术语「" + term + "」重复，保留首条");
                    }
                    continue;
                }
                List<String> aliases = new ArrayList<>();
                for (JsonNode alias : item.path("aliases")) {
                    String value = alias.asText("").trim();
                    if (!value.isEmpty() && !value.equals(term) && !aliases.contains(value)) {
                        aliases.add(value);
                    }
                }
                List<String> related = new ArrayList<>();
                for (JsonNode relation : item.path("related")) {
                    String value = relation.asText("").trim();
                    if (!value.isEmpty() && !value.equals(term) && !related.contains(value)) {
                        related.add(value);
                    }
                }
                concepts.add(new ConceptRule(term, Collections.unmodifiableList(aliases),
                        Collections.unmodifiableList(related),
                        item.path("category").asText("").trim()));
            }
        }
        // 关联关系必须指向词表内已定义的实体，否则链接时会出现悬空引用
        for (EntityRule rule : entities) {
            for (String relation : rule.related()) {
                if (!names.contains(relation)) {
                    warnings.add("实体「" + rule.name() + "」关联的「" + relation + "」未在词表中定义");
                }
            }
        }
        Set<String> singleCharAllow = new LinkedHashSet<>();
        int singleCharMaxWeight = 6;
        JsonNode policyNode = root.path("singleCharPolicy");
        if (policyNode.isObject()) {
            singleCharMaxWeight = policyNode.path("maxWeight").asInt(singleCharMaxWeight);
            for (JsonNode item : policyNode.path("allow")) {
                String text = item.asText("").trim();
                if (text.length() == 1) {
                    singleCharAllow.add(text);
                } else if (!text.isEmpty()) {
                    warnings.add("单字复核白名单「" + text + "」不是单字，已忽略");
                }
            }
        }

        Map<String, Integer> attributeWeights = new LinkedHashMap<>();
        JsonNode weightNode = root.path("attributeWeights");
        if (weightNode.isObject()) {
            for (var entry = weightNode.fields(); entry.hasNext(); ) {
                var field = entry.next();
                String keyword = field.getKey() == null ? "" : field.getKey().trim();
                int weight = field.getValue().asInt(0);
                if (keyword.isEmpty() || weight <= 0) {
                    warnings.add("属性权重「" + keyword + "」非法，已跳过");
                    continue;
                }
                weight = Math.min(weight, MAX_ATTRIBUTE_BONUS);
                // 单字词泛化风险高：未评审过的收敛到 3 分，评审过的不得超过配置上限
                if (keyword.length() == 1) {
                    if (!singleCharAllow.contains(keyword)) {
                        warnings.add("单字属性词「" + keyword + "」未在复核白名单，权重收敛为 3，请走复核流程");
                        weight = Math.min(weight, 3);
                    } else if (weight > singleCharMaxWeight) {
                        warnings.add("单字属性词「" + keyword + "」权重 " + weight
                                + " 超过复核上限 " + singleCharMaxWeight + "，已收敛");
                        weight = singleCharMaxWeight;
                    }
                }
                attributeWeights.put(keyword, weight);
            }
        }
        return new KnowledgeLexicon(version, synonyms, entities, concepts, attributeWeights,
                singleCharAllow, singleCharMaxWeight, warnings);
    }

    /** 查询与标题都命中同一实体时返回该实体的权重；多实体命中取最大值 */
    public int bestBonus(String normalizedQuery, String title) {
        if (normalizedQuery == null || title == null || normalizedQuery.isBlank()) {
            return 0;
        }
        int best = 0;
        for (EntityRule rule : entities) {
            if (rule.matchesQuery(normalizedQuery) && rule.matchesTitle(title)) {
                best = Math.max(best, rule.weight());
            }
        }
        return best;
    }

    /**
     * 属性加权：提问命中属性关键词、且该属性属于标题里的实体时加分。
     * 例如「尿管怎么固定」→ 命中实体「尿管」+ 属性「固定方式」；
     * 一个实体最多加 {@link #MAX_ATTRIBUTE_BONUS} 分，避免细节词压过实体本身。
     */
    public int attributeBonus(String normalizedQuery, String title) {
        if (normalizedQuery == null || title == null || normalizedQuery.isBlank()
                || attributeWeights.isEmpty()) {
            return 0;
        }
        int best = 0;
        for (EntityRule rule : entities) {
            if (!rule.matchesTitle(title)) {
                continue;
            }
            String attributes = attributeText(rule);
            int bonus = 0;
            for (Map.Entry<String, Integer> weight : attributeWeights.entrySet()) {
                if (normalizedQuery.contains(weight.getKey()) && attributes.contains(weight.getKey())) {
                    bonus += weight.getValue();
                }
            }
            best = Math.max(best, Math.min(bonus, MAX_ATTRIBUTE_BONUS));
        }
        return best;
    }

    private static String attributeText(EntityRule rule) {
        StringBuilder text = new StringBuilder(rule.scenario()).append('\n');
        rule.attributes().forEach((key, value) ->
                text.append(key).append('：').append(value).append('\n'));
        return text.toString();
    }

    /**
     * 管路/造口类意图判定：提问点名了某类器械，且条目标题也属于该器械。
     * 用于「拔了尿管尿不出来」这类"器械 + 症状"双意图问法：器械条目优先，
     * 症状条目保留在后续名次，避免通用症状条目压过具体器械。
     */
    public boolean isTubeIntent(String normalizedQuery, String title) {
        if (normalizedQuery == null || title == null || normalizedQuery.isBlank()) {
            return false;
        }
        for (EntityRule rule : entities) {
            if (!TUBE_CATEGORIES.contains(rule.category())) {
                continue;
            }
            if (rule.matchesQuery(normalizedQuery) && rule.matchesTitle(title)) {
                return true;
            }
        }
        return false;
    }

    /** 实体名是否出现在给定文本中，用于"词条是否真的有用"的巡检 */
    public List<String> entitiesAbsentFrom(String corpus) {
        List<String> missing = new ArrayList<>();
        for (EntityRule rule : entities) {
            if (!rule.matchesTitle(corpus)) {
                missing.add(rule.name());
            }
        }
        return missing;
    }

    private static Resource resolve(String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        if (location.startsWith("classpath:")) {
            return new ClassPathResource(location.substring("classpath:".length()));
        }
        return new FileSystemResource(location);
    }

    /**
     * 查询扩展：用户说法命中某个概念时，把同概念的其他别名和相关词一起带出来。
     * 例如「褥疮怎么护理」→ 压疮 / 压力性损伤 / 翻身 / 减压垫。
     * <p>
     * 只返回原话里没有的词，避免同一词被重复计分。
     */
    public List<String> queryExpansions(String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isBlank() || concepts.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> extra = new LinkedHashSet<>();
        for (ConceptRule rule : concepts) {
            if (!rule.matches(normalizedQuery)) {
                continue;
            }
            addIfAbsent(extra, normalizedQuery, rule.term());
            rule.aliases().forEach(alias -> addIfAbsent(extra, normalizedQuery, alias));
            rule.related().forEach(term -> addIfAbsent(extra, normalizedQuery, term));
        }
        return new ArrayList<>(extra);
    }

    /**
     * 条目级扩展关键词：按条目标签反查概念，把同概念别名与相关词并入。
     * 标签本身就是人工核对过的核心词，这里只做"同义词归并"，不引入新主题。
     */
    public List<String> expandedKeywords(List<String> tags) {
        if (tags == null || tags.isEmpty() || concepts.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> extra = new LinkedHashSet<>();
        for (String tag : tags) {
            String clean = tag == null ? "" : tag.trim();
            if (clean.length() < 2) {
                continue;
            }
            for (ConceptRule rule : concepts) {
                if (!rule.matchesTag(clean)) {
                    continue;
                }
                addIfAbsent(extra, clean, rule.term());
                rule.aliases().forEach(alias -> addIfAbsent(extra, clean, alias));
                rule.related().forEach(term -> addIfAbsent(extra, clean, term));
            }
        }
        return new ArrayList<>(extra);
    }

    /**
     * 关键词全集：实体名/别名 + 概念标准词/别名/相关词 + 同义词表。
     * 语音意图识别与文本检索共用这一份，避免两边词表各自维护后漂移。
     */
    public List<String> keywordUniverse() {
        LinkedHashSet<String> words = new LinkedHashSet<>();
        for (EntityRule rule : entities) {
            words.addAll(rule.aliases());
        }
        for (ConceptRule rule : concepts) {
            words.add(rule.term());
            words.addAll(rule.aliases());
            words.addAll(rule.related());
        }
        synonyms.forEach((key, values) -> {
            words.add(key);
            words.addAll(values);
        });
        words.removeIf(word -> word == null || word.length() < 2);
        return new ArrayList<>(words);
    }

    private static void addIfAbsent(Set<String> target, String existing, String candidate) {
        if (candidate != null && candidate.length() >= 2
                && !existing.contains(candidate) && !target.contains(candidate)) {
            target.add(candidate);
        }
    }

    public String version() {
        return version;
    }

    public Map<String, List<String>> synonyms() {
        return synonyms;
    }

    public List<EntityRule> entities() {
        return entities;
    }

    public List<ConceptRule> concepts() {
        return concepts;
    }

    public Map<String, Integer> attributeWeights() {
        return attributeWeights;
    }

    public List<String> warnings() {
        return warnings;
    }
}