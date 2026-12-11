package com.example.ylysh.service.knowledge.graph;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

/**
 * 知识图谱边：两个节点之间的一条有向关系，必须携带原文溯源四要素（chunkKey / snippet / 偏移）。
 * <p>
 * 边只从「原文里真的出现过的线索」生成：词表里 {@code related} 这类没有原文落点的关联不建边，
 * 只用于查询扩展，因此任意一条边都能被人工核对回具体条目与句子。
 *
 * @param fromKey     起点节点键
 * @param toKey       终点节点键
 * @param relation    关系类型（{@link #MENTIONS} 等）
 * @param weight      路径打分权重
 * @param chunkKey    证据所在切片
 * @param snippet     证据原文片段（句子或标签）
 * @param offsetStart 片段在切片正文中的起始偏移（0 表示无精确偏移）
 * @param offsetEnd   片段在切片正文中的结束偏移
 * @param contentHash 切片正文 MD5，用于增量复用抽取结果
 * @param props       附加属性：属性键值、共享标签、来源标记（rule/llm）
 */
public record KnowledgeGraphEdge(String fromKey, String toKey, String relation, double weight,
                                 String chunkKey, String snippet, int offsetStart, int offsetEnd,
                                 String contentHash, Map<String, Object> props) {

    public static final String MENTIONS = "MENTIONS";
    public static final String CO_OCCURS = "CO_OCCURS";
    public static final String INTERACTS_WITH = "INTERACTS_WITH";
    public static final String HAS_ATTRIBUTE = "HAS_ATTRIBUTE";
    public static final String SAME_TOPIC = "SAME_TOPIC";

    /** 各关系的默认路径权重：命中越直接越高，主题相似最低 */
    public static final double W_MENTIONS = 1.0;
    public static final double W_INTERACTS = 0.8;
    public static final double W_ATTRIBUTE = 0.6;
    public static final double W_CO_OCCURS = 0.5;
    public static final double W_SAME_TOPIC = 0.4;

    public KnowledgeGraphEdge {
        props = props == null ? Map.of() : Map.copyOf(props);
        snippet = snippet == null ? "" : snippet;
        chunkKey = chunkKey == null ? "" : chunkKey;
    }

    /** 幂等键：同一条关系片段只落一行，重复构建不会产生重复边 */
    public String edgeKey() {
        return md5(fromKey + "|" + relation + "|" + toKey + "|" + chunkKey + "|" + snippet);
    }

    /** 关系默认权重，供抽取与检索共用一个口径 */
    public static double weightOf(String relation) {
        return switch (relation == null ? "" : relation) {
            case MENTIONS -> W_MENTIONS;
            case INTERACTS_WITH -> W_INTERACTS;
            case HAS_ATTRIBUTE -> W_ATTRIBUTE;
            case CO_OCCURS -> W_CO_OCCURS;
            case SAME_TOPIC -> W_SAME_TOPIC;
            default -> 0.3;
        };
    }

    static String md5(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            return HexFormat.of().formatHex(digest.digest(
                    (text == null ? "" : text).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }
}
