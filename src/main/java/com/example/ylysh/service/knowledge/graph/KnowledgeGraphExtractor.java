package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 规则 + 词表的知识图谱抽取器：纯函数、无 Spring 依赖，可离线单测。
 * <p>
 * 抽取口径（也是溯源口径）：
 * <ul>
 *   <li>实体/概念：词表 name+aliases 在正文中<b>最长优先</b>匹配，生成 {@code MENTIONS} 边，
 *       记录别名在正文中的偏移与所在句子；</li>
 *   <li>属性：实体出现在切片后，属性键或属性值片段也在正文出现时生成 {@code HAS_ATTRIBUTE}；</li>
 *   <li>关系：同切片共现生成 {@code CO_OCCURS}，同句出现「同服/联用/相互作用」等线索时升级为
 *       {@code INTERACTS_WITH}；</li>
 *   <li>主题：标签建 {@code topic:} 节点，补足词表外主题；切片间共享实体或标签 ≥2 生成
 *       {@code SAME_TOPIC}。</li>
 * </ul>
 * 每条边都带 chunkKey + snippet + 偏移，测试可直接断言片段能在原文定位。
 * 单切片上限（20 实体 / 60 对共现 / 3 条同主题）用于防止边数爆炸。
 */
public final class KnowledgeGraphExtractor {

    /** 抽取器版本：抽取规则变化必须升版本，驱动图谱重建 */
    public static final String VERSION = "1.0";

    private static final int MAX_ENTITIES_PER_CHUNK = 20;
    private static final int MAX_PAIRS_PER_CHUNK = 60;
    private static final int MAX_ATTRIBUTES_PER_CHUNK = 40;
    private static final int MAX_SAME_TOPIC_PER_CHUNK = 3;
    private static final int MAX_SNIPPET_CHARS = 80;
    private static final String SENTENCE_ENDS = "。！？；\n";

    /** 交互线索词：出现时把共现升级为「相互作用」，避免把并列罗列误当风险关系 */
    private static final List<String> INTERACTION_CUES = List.of(
            "相互作用", "同服", "同时服", "一起服", "同时吃", "一起吃", "间隔", "联用", "合用",
            "叠加", "避免同", "增加出血", "影响药效", "配伍");

    /** 通用标签不进图：它们是分类词，不是主题 */
    private static final Set<String> TOPIC_STOPWORDS = Set.of(
            "观察", "记录", "预防", "处理", "护理", "注意", "安全", "用药", "健康", "科普",
            "家庭", "日常", "管理", "评估", "识别", "应对", "误区", "要点", "原则", "方法",
            "措施", "建议", "提醒", "禁忌", "症状", "原因", "表现", "就医", "复查", "宣教");

    private KnowledgeGraphExtractor() {
    }

    /**
     * 全量抽取。
     *
     * @param chunks  知识库切片
     * @param lexicon 词表；为空时退化为只用标签建主题节点
     */
    public static Extraction extract(List<KnowledgeChunk> chunks, KnowledgeLexicon lexicon) {
        return extract(chunks, lexicon, Set.of());
    }

    /**
     * 增量抽取：{@code keepEdgeChunks} 内的切片复用库里已有边，不再重复生成其边；
     * 但这些切片的实体集合仍参与 SAME_TOPIC 计算，保证新切片能连到未变更条目。
     */
    public static Extraction extract(List<KnowledgeChunk> chunks, KnowledgeLexicon lexicon,
                                     Set<String> keepEdgeChunks) {
        List<KnowledgeChunk> source = chunks == null ? List.of() : chunks;
        KnowledgeLexicon lex = lexicon == null ? KnowledgeLexicon.defaults() : lexicon;
        Set<String> keep = keepEdgeChunks == null ? Set.of() : keepEdgeChunks;

        List<KnowledgeGraphNode> nodes = new ArrayList<>();
        Map<String, KnowledgeGraphNode> nodeByKey = new LinkedHashMap<>();
        Map<String, String> aliasToEntity = new HashMap<>();
        for (KnowledgeLexicon.EntityRule rule : lex.entities()) {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("weight", rule.weight());
            props.put("source", "lexicon");
            if (!rule.scenario().isBlank()) {
                props.put("scenario", rule.scenario());
            }
            if (!rule.attributes().isEmpty()) {
                props.put("attributes", rule.attributes());
            }
            if (!rule.related().isEmpty()) {
                props.put("related", rule.related());
            }
            KnowledgeGraphNode node = KnowledgeGraphNode.entity(rule.name(), rule.category(),
                    rule.aliases(), props);
            addNode(node, nodes, nodeByKey);
            for (String alias : rule.aliases()) {
                aliasToEntity.put(alias, rule.name());
            }
        }
        Map<String, KnowledgeLexicon.ConceptRule> conceptByKey = new LinkedHashMap<>();
        for (KnowledgeLexicon.ConceptRule rule : lex.concepts()) {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("source", "lexicon");
            if (!rule.related().isEmpty()) {
                props.put("related", rule.related());
            }
            // 术语本身必须参与实体链接：ConceptRule.aliases 不含 term，单独补上
            List<String> conceptAliases = new ArrayList<>();
            conceptAliases.add(rule.term());
            conceptAliases.addAll(rule.aliases());
            KnowledgeGraphNode node = KnowledgeGraphNode.concept(rule.term(), rule.category(),
                    conceptAliases, props);
            addNode(node, nodes, nodeByKey);
            conceptByKey.put(node.key(), rule);
        }

        List<KnowledgeGraphEdge> edges = new ArrayList<>();
        Map<String, ChunkExtraction> chunkResults = new LinkedHashMap<>();
        Map<String, Set<String>> chunkEntities = new LinkedHashMap<>();
        Map<String, Set<String>> chunkTags = new LinkedHashMap<>();
        Map<String, String> chunkHashes = new LinkedHashMap<>();

        for (KnowledgeChunk chunk : source) {
            if (chunk == null || chunk.key() == null || chunk.key().isBlank()) {
                continue;
            }
            String chunkKey = KnowledgeGraphNode.CHUNK_PREFIX + chunk.key();
            String content = chunk.content() == null ? "" : chunk.content();
            String contentHash = KnowledgeGraphEdge.md5(chunk.text());
            chunkHashes.put(chunk.key(), contentHash);
            addNode(chunkNode(chunk, contentHash), nodes, nodeByKey);
            boolean keepEdges = keep.contains(chunk.key());

            // 1. 实体/概念识别：最长优先 + 去重叠
            List<Mention> mentions = mentions(content, aliasToEntity, conceptByKey);
            Set<String> entityNames = new LinkedHashSet<>();
            int entityCount = 0;
            for (Mention mention : mentions) {
                if (entityCount >= MAX_ENTITIES_PER_CHUNK) {
                    break;
                }
                KnowledgeGraphNode mentionNode = nodeByKey.get(mention.nodeKey);
                if (mentionNode == null) {
                    continue;
                }
                if (KnowledgeGraphNode.TYPE_ENTITY.equals(mentionNode.type())) {
                    entityCount++;
                    entityNames.add(mentionNode.name());
                }
                if (!keepEdges) {
                    edges.add(new KnowledgeGraphEdge(mention.nodeKey, chunkKey,
                            KnowledgeGraphEdge.MENTIONS, KnowledgeGraphEdge.W_MENTIONS,
                            chunk.key(), snippet(content, mention.start), mention.start, mention.end,
                            contentHash, Map.of("alias", mention.alias)));
                }
            }
            chunkEntities.put(chunk.key(), entityNames);

            // 2. 属性抽取：实体已出现且属性键/值片段能在正文找到
            if (!keepEdges) {
                attributeEdges(content, contentHash, chunk.key(), chunkKey, entityNames,
                        nodeByKey, edges);
            }

            // 3. 关系抽取：同切片共现，含线索词时升级为相互作用
            if (!keepEdges) {
                coOccurrenceEdges(content, contentHash, chunk.key(), mentions, edges);
            }

            // 4. 主题节点：标签补足词表外覆盖
            Set<String> topics = new LinkedHashSet<>();
            if (!keepEdges) {
                for (String tag : chunk.tagsOrEmpty()) {
                    String clean = tag == null ? "" : tag.trim();
                    if (clean.length() < 2 || TOPIC_STOPWORDS.contains(clean)
                            || aliasToEntity.containsKey(clean)) {
                        continue;
                    }
                    topics.add(clean);
                    KnowledgeGraphNode topicNode = KnowledgeGraphNode.topic(clean,
                            Map.of("source", "tag"));
                    addNode(topicNode, nodes, nodeByKey);
                    int position = content.indexOf(clean);
                    edges.add(new KnowledgeGraphEdge(topicNode.key(), chunkKey,
                            KnowledgeGraphEdge.MENTIONS, KnowledgeGraphEdge.W_MENTIONS,
                            chunk.key(), clean, Math.max(position, 0),
                            position < 0 ? 0 : position + clean.length(),
                            contentHash, Map.of("source", "tag")));
                }
            }
            chunkTags.put(chunk.key(), new LinkedHashSet<>(chunk.tagsOrEmpty()));
            chunkResults.put(chunk.key(), new ChunkExtraction(chunk.key(), contentHash,
                    List.copyOf(entityNames), List.copyOf(topics)));
        }

        // 5. 切片间同主题：共享实体或标签 ≥2，写一条有向边即可（检索双向遍历）
        sameTopicEdges(source, chunkEntities, chunkTags, chunkHashes, keep, aliasToEntity, edges);

        // 同一 chunk 内多次提及会生成同一条关系片段，落库前按幂等键去重
        Map<String, KnowledgeGraphEdge> unique = new LinkedHashMap<>();
        for (KnowledgeGraphEdge edge : edges) {
            unique.putIfAbsent(edge.edgeKey(), edge);
        }
        return new Extraction(List.copyOf(nodes), List.copyOf(unique.values()),
                Map.copyOf(chunkResults));
    }

    /**
     * 增量计划：把切片分成「复用 / 重抽 / 删除」三组。
     *
     * @param chunks              当前文档切片
     * @param existingByChunkKey  库里已有的 chunkKey → contentHash
     */
    public static ReusePlan planReuse(List<KnowledgeChunk> chunks, Map<String, String> existingByChunkKey) {
        List<KnowledgeChunk> source = chunks == null ? List.of() : chunks;
        Map<String, String> existing = existingByChunkKey == null ? Map.of() : existingByChunkKey;
        List<KnowledgeChunk> reused = new ArrayList<>();
        List<KnowledgeChunk> reextract = new ArrayList<>();
        Map<String, String> hashes = new LinkedHashMap<>();
        Set<String> present = new LinkedHashSet<>();
        for (KnowledgeChunk chunk : source) {
            if (chunk == null || chunk.key() == null || chunk.key().isBlank()) {
                continue;
            }
            present.add(chunk.key());
            String hash = KnowledgeGraphEdge.md5(chunk.text());
            hashes.put(chunk.key(), hash);
            if (hash.equals(existing.get(chunk.key()))) {
                reused.add(chunk);
            } else {
                reextract.add(chunk);
            }
        }
        List<String> deleted = new ArrayList<>();
        for (String key : existing.keySet()) {
            if (!present.contains(key)) {
                deleted.add(key);
            }
        }
        return new ReusePlan(List.copyOf(reused), List.copyOf(reextract), List.copyOf(deleted),
                Map.copyOf(hashes));
    }

    private static void attributeEdges(String content, String contentHash, String chunkKey,
                                       String chunkNodeKey, Set<String> entityNames,
                                       Map<String, KnowledgeGraphNode> nodeByKey,
                                       List<KnowledgeGraphEdge> edges) {
        int created = 0;
        for (String entityName : entityNames) {
            KnowledgeGraphNode entityNode = nodeByKey.get(KnowledgeGraphNode.ENTITY_PREFIX + entityName);
            if (entityNode == null || !(entityNode.props().get("attributes") instanceof Map<?, ?> attributes)) {
                continue;
            }
            for (Map.Entry<?, ?> entry : attributes.entrySet()) {
                if (created >= MAX_ATTRIBUTES_PER_CHUNK) {
                    return;
                }
                String key = String.valueOf(entry.getKey());
                String value = String.valueOf(entry.getValue());
                int position = content.indexOf(key);
                String probe = value.length() > 8 ? value.substring(0, 8) : value;
                if (position < 0) {
                    position = content.indexOf(probe);
                }
                if (position < 0) {
                    continue;
                }
                int end = position + (content.startsWith(key, position) ? key.length() : probe.length());
                Map<String, Object> props = new LinkedHashMap<>();
                props.put("attribute", key);
                props.put("value", value);
                edges.add(new KnowledgeGraphEdge(entityNode.key(), chunkNodeKey,
                        KnowledgeGraphEdge.HAS_ATTRIBUTE, KnowledgeGraphEdge.W_ATTRIBUTE,
                        chunkKey, snippet(content, position), position, end, contentHash, props));
                created++;
            }
        }
    }

    private static void coOccurrenceEdges(String content, String contentHash, String chunkKey,
                                          List<Mention> mentions, List<KnowledgeGraphEdge> edges) {
        List<Mention> entities = new ArrayList<>();
        for (Mention mention : mentions) {
            if (KnowledgeGraphNode.ENTITY_PREFIX.equals(prefixOf(mention.nodeKey))) {
                entities.add(mention);
            }
        }
        int pairs = 0;
        for (int i = 0; i < entities.size(); i++) {
            for (int j = i + 1; j < entities.size(); j++) {
                if (pairs >= MAX_PAIRS_PER_CHUNK) {
                    return;
                }
                Mention left = entities.get(i);
                Mention right = entities.get(j);
                if (left.nodeKey.equals(right.nodeKey)) {
                    continue;
                }
                String sentence = sharedSentence(content, left.start, right.start);
                boolean interacts = INTERACTION_CUES.stream().anyMatch(sentence::contains);
                String relation = interacts ? KnowledgeGraphEdge.INTERACTS_WITH
                        : KnowledgeGraphEdge.CO_OCCURS;
                String snippet = snippetFromSentence(sentence, left.start, content);
                edges.add(new KnowledgeGraphEdge(left.nodeKey, right.nodeKey, relation,
                        KnowledgeGraphEdge.weightOf(relation), chunkKey, snippet,
                        left.start, left.end, contentHash, Map.of()));
                pairs++;
            }
        }
    }

    private static void sameTopicEdges(List<KnowledgeChunk> chunks,
                                       Map<String, Set<String>> chunkEntities,
                                       Map<String, Set<String>> chunkTags,
                                       Map<String, String> chunkHashes,
                                       Set<String> keep,
                                       Map<String, String> aliasToEntity,
                                       List<KnowledgeGraphEdge> edges) {
        for (int i = 0; i < chunks.size(); i++) {
            KnowledgeChunk chunk = chunks.get(i);
            if (chunk == null || chunk.key() == null || chunk.key().isBlank() || keep.contains(chunk.key())) {
                continue;
            }
            Set<String> entities = chunkEntities.getOrDefault(chunk.key(), Set.of());
            Set<String> tags = chunkTags.getOrDefault(chunk.key(), Set.of());
            List<Map.Entry<KnowledgeChunk, Integer>> candidates = new ArrayList<>();
            for (int j = 0; j < chunks.size(); j++) {
                if (i == j) {
                    continue;
                }
                KnowledgeChunk other = chunks.get(j);
                if (other == null || other.key() == null) {
                    continue;
                }
                int sharedEntities = overlap(entities, chunkEntities.getOrDefault(other.key(), Set.of()));
                int sharedTags = overlap(tags, chunkTags.getOrDefault(other.key(), Set.of()));
                if (sharedEntities >= 2 || sharedTags >= 2) {
                    candidates.add(Map.entry(other, sharedEntities * 2 + sharedTags));
                }
            }
            candidates.sort(Comparator.comparingInt((Map.Entry<KnowledgeChunk, Integer> entry) -> entry.getValue())
                    .reversed());
            int added = 0;
            for (Map.Entry<KnowledgeChunk, Integer> candidate : candidates) {
                if (added >= MAX_SAME_TOPIC_PER_CHUNK) {
                    break;
                }
                KnowledgeChunk other = candidate.getKey();
                String shared = firstShared(entities, chunkEntities.getOrDefault(other.key(), Set.of()));
                if (shared.isEmpty()) {
                    shared = firstShared(tags, chunkTags.getOrDefault(other.key(), Set.of()));
                }
                // 证据片段必须能在本条目原文/标签里核对；实体名不在原文时退回其实体别名
                String evidence = locatable(chunk, shared, aliasToEntity);
                if (evidence.isEmpty()) {
                    continue;
                }
                edges.add(new KnowledgeGraphEdge(
                        KnowledgeGraphNode.CHUNK_PREFIX + chunk.key(),
                        KnowledgeGraphNode.CHUNK_PREFIX + other.key(),
                        KnowledgeGraphEdge.SAME_TOPIC, KnowledgeGraphEdge.W_SAME_TOPIC,
                        chunk.key(), evidence, 0, 0,
                        chunkHashes.getOrDefault(chunk.key(), ""),
                        Map.of("shared", shared)));
                added++;
            }
        }
    }

    /** 词表最长优先匹配 + 丢弃重叠：同一起点先取长词，避免「华法林」被更短的别名切碎 */
    private static List<Mention> mentions(String content,
                                          Map<String, String> aliasToEntity,
                                          Map<String, KnowledgeLexicon.ConceptRule> conceptByKey) {
        List<Mention> found = new ArrayList<>();
        if (content.isEmpty()) {
            return found;
        }
        for (Map.Entry<String, String> entry : aliasToEntity.entrySet()) {
            String alias = entry.getKey();
            if (alias == null || alias.length() < 2) {
                continue;
            }
            int from = 0;
            while (true) {
                int index = content.indexOf(alias, from);
                if (index < 0) {
                    break;
                }
                found.add(new Mention(KnowledgeGraphNode.ENTITY_PREFIX + entry.getValue(),
                        alias, index, index + alias.length()));
                from = index + alias.length();
            }
        }
        for (KnowledgeLexicon.ConceptRule rule : conceptByKey.values()) {
            for (String term : concatConceptWords(rule)) {
                if (term.length() < 2) {
                    continue;
                }
                int from = 0;
                while (true) {
                    int index = content.indexOf(term, from);
                    if (index < 0) {
                        break;
                    }
                    found.add(new Mention(KnowledgeGraphNode.CONCEPT_PREFIX + rule.term(),
                            term, index, index + term.length()));
                    from = index + term.length();
                }
            }
        }
        found.sort(Comparator.comparingInt(Mention::start)
                .thenComparing(Comparator.comparingInt((Mention mention) ->
                        mention.end - mention.start).reversed()));
        List<Mention> kept = new ArrayList<>();
        int cursor = -1;
        for (Mention mention : found) {
            if (mention.start < cursor) {
                continue;
            }
            kept.add(mention);
            cursor = mention.end;
        }
        return kept;
    }

    private static List<String> concatConceptWords(KnowledgeLexicon.ConceptRule rule) {
        List<String> words = new ArrayList<>();
        words.add(rule.term());
        words.addAll(rule.aliases());
        return words;
    }

    private static String snippet(String content, int position) {
        if (content.isEmpty()) {
            return "";
        }
        int start = position;
        while (start > 0 && SENTENCE_ENDS.indexOf(content.charAt(start - 1)) < 0) {
            start--;
        }
        int end = position;
        while (end < content.length() && SENTENCE_ENDS.indexOf(content.charAt(end)) < 0) {
            end++;
        }
        end = Math.min(Math.max(end + 1, start + 1), content.length());
        if (end - start > MAX_SNIPPET_CHARS) {
            end = Math.min(start + MAX_SNIPPET_CHARS, content.length());
        }
        return content.substring(start, end).trim();
    }

    private static String sharedSentence(String content, int left, int right) {
        int start = Math.min(left, right);
        while (start > 0 && SENTENCE_ENDS.indexOf(content.charAt(start - 1)) < 0) {
            start--;
        }
        int end = Math.max(left, right);
        while (end < content.length() && SENTENCE_ENDS.indexOf(content.charAt(end)) < 0) {
            end++;
        }
        end = Math.min(end + 1, content.length());
        String sentence = content.substring(start, end);
        // 两个实体不在同一句时退回左实体所在句，保证片段仍能定位
        return sentence.contains(content.substring(left, Math.min(left + 1, content.length())))
                ? sentence : snippet(content, left);
    }

    private static String snippetFromSentence(String sentence, int position, String content) {
        if (sentence == null || sentence.isBlank()) {
            return snippet(content, position);
        }
        return sentence.length() > MAX_SNIPPET_CHARS ? sentence.substring(0, MAX_SNIPPET_CHARS) : sentence;
    }

    private static String prefixOf(String nodeKey) {
        int index = nodeKey.indexOf(':');
        return index < 0 ? "" : nodeKey.substring(0, index + 1);
    }

    /**
     * 同主题边的证据片段：优先用原文出现形式，实体名不在原文时退回其别名，
     * 都找不到则放弃这条边——宁可少一条关联，也不留下无法核对的证据。
     */
    private static String locatable(KnowledgeChunk chunk, String shared,
                                    Map<String, String> aliasToEntity) {
        if (shared == null || shared.isBlank()) {
            return "";
        }
        String text = chunk.text();
        if (text.contains(shared)) {
            return shared;
        }
        if (chunk.tagsOrEmpty().stream().anyMatch(tag -> tag != null
                && (tag.contains(shared) || shared.contains(tag)))) {
            return shared;
        }
        for (Map.Entry<String, String> entry : aliasToEntity.entrySet()) {
            if (!shared.equals(entry.getValue())) {
                continue;
            }
            String alias = entry.getKey();
            if (alias != null && alias.length() >= 2 && text.contains(alias)) {
                return alias;
            }
        }
        return "";
    }

    private static int overlap(Set<String> left, Set<String> right) {
        int count = 0;
        for (String item : left) {
            if (right.contains(item)) {
                count++;
            }
        }
        return count;
    }

    private static String firstShared(Set<String> left, Set<String> right) {
        for (String item : left) {
            if (right.contains(item)) {
                return item;
            }
        }
        return "";
    }

    private static void addNode(KnowledgeGraphNode node, List<KnowledgeGraphNode> nodes,
                                Map<String, KnowledgeGraphNode> nodeByKey) {
        if (nodeByKey.putIfAbsent(node.key(), node) == null) {
            nodes.add(node);
        }
    }

    private static KnowledgeGraphNode chunkNode(KnowledgeChunk chunk, String contentHash) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("content", chunk.content() == null ? "" : chunk.content());
        props.put("category", chunk.category() == null ? "" : chunk.category());
        props.put("source", chunk.source() == null ? "" : chunk.source());
        props.put("issuer", chunk.issuer() == null ? "" : chunk.issuer());
        props.put("reviewedAt", chunk.reviewedAt() == null ? "" : chunk.reviewedAt());
        props.put("tags", chunk.tagsOrEmpty());
        props.put("evidenceLevel", chunk.evidenceLevel() == null ? "" : chunk.evidenceLevel());
        return new KnowledgeGraphNode(KnowledgeGraphNode.CHUNK_PREFIX + chunk.key(),
                KnowledgeGraphNode.TYPE_CHUNK, chunk.title(), chunk.category(),
                List.of(chunk.title()), props, contentHash);
    }

    private record Mention(String nodeKey, String alias, int start, int end) {
    }

    /**
     * 抽取结果：全部节点、边，以及每个切片的抽取摘要（实体/主题/哈希）。
     */
    public record Extraction(List<KnowledgeGraphNode> nodes, List<KnowledgeGraphEdge> edges,
                             Map<String, ChunkExtraction> chunks) {

        public static Extraction empty() {
            return new Extraction(List.of(), List.of(), Map.of());
        }

        public int edgesOf(String chunkKey) {
            int count = 0;
            for (KnowledgeGraphEdge edge : edges) {
                if (edge.chunkKey().equals(chunkKey)) {
                    count++;
                }
            }
            return count;
        }
    }

    /** 单切片抽取摘要，用于增量构建与验收展示 */
    public record ChunkExtraction(String chunkKey, String contentHash, List<String> entities,
                                  List<String> topics) {
    }

    /**
     * 增量分组：{@code reused} 复用旧边，{@code reextract} 需要重抽，{@code deleted} 需要清边。
     */
    public record ReusePlan(List<KnowledgeChunk> reused, List<KnowledgeChunk> reextract,
                            List<String> deleted, Map<String, String> hashes) {
    }
}
