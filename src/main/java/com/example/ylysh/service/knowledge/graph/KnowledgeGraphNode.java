package com.example.ylysh.service.knowledge.graph;

import java.util.List;
import java.util.Map;

/**
 * 知识图谱节点：实体 / 概念 / 主题 / 文本切片。
 * <p>
 * 节点键自带类型前缀（{@code entity:华法林}、{@code chunk:抗凝药出血时怎么办}），
 * 这样实体与同名条目不会在同一个命名空间里打架，也便于按前缀做实体链接与路径终点判断。
 *
 * @param key         节点键（带类型前缀）
 * @param type        节点类型：ENTITY / CONCEPT / TOPIC / CHUNK
 * @param name        展示名（实体名 / 术语 / 标签 / 条目标题）
 * @param category    分类（实体分类或条目分类，可空）
 * @param aliases     别名，用于实体链接
 * @param props       附加属性：实体属性表、chunk 元数据
 * @param contentHash chunk 节点专用：正文 MD5，用于增量抽取
 */
public record KnowledgeGraphNode(String key, String type, String name, String category,
                                 List<String> aliases, Map<String, Object> props,
                                 String contentHash) {

    public static final String TYPE_ENTITY = "ENTITY";
    public static final String TYPE_CONCEPT = "CONCEPT";
    public static final String TYPE_TOPIC = "TOPIC";
    public static final String TYPE_CHUNK = "CHUNK";

    public static final String ENTITY_PREFIX = "entity:";
    public static final String CONCEPT_PREFIX = "concept:";
    public static final String TOPIC_PREFIX = "topic:";
    public static final String CHUNK_PREFIX = "chunk:";

    public KnowledgeGraphNode {
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
        props = props == null ? Map.of() : Map.copyOf(props);
    }

    public static KnowledgeGraphNode entity(String name, String category, List<String> aliases,
                                            Map<String, Object> props) {
        return new KnowledgeGraphNode(ENTITY_PREFIX + name, TYPE_ENTITY, name, category,
                aliases, props, "");
    }

    public static KnowledgeGraphNode concept(String term, String category, List<String> aliases,
                                             Map<String, Object> props) {
        return new KnowledgeGraphNode(CONCEPT_PREFIX + term, TYPE_CONCEPT, term, category,
                aliases, props, "");
    }

    public static KnowledgeGraphNode topic(String tag, Map<String, Object> props) {
        return new KnowledgeGraphNode(TOPIC_PREFIX + tag, TYPE_TOPIC, tag, "", List.of(tag),
                props, "");
    }

    public boolean isChunk() {
        return TYPE_CHUNK.equals(type);
    }

    public String propText(String key) {
        Object value = props.get(key);
        return value == null ? "" : String.valueOf(value);
    }
}
