package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.knowledge.KnowledgeChunk;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 不可变内存知识图谱：节点、边与切片正文的只读视图，供检索与调试共用。
 * <p>
 * 边是有向的，但检索需要双向可达（实体→切片是 MENTIONS，主题→切片同理），
 * 因此这里同时维护出边与入边索引；遍历时两边都看，避免把图写成单向链表。
 */
public final class KnowledgeGraph {

    /** 空图常量：未构建、关闭或降级时使用 */
    public static final KnowledgeGraph EMPTY = new KnowledgeGraph(List.of(), List.of());

    private final Map<String, KnowledgeGraphNode> nodes;
    private final List<KnowledgeGraphEdge> edges;
    private final Map<String, List<KnowledgeGraphEdge>> outgoing;
    private final Map<String, List<KnowledgeGraphEdge>> incoming;
    private final Map<String, KnowledgeChunk> chunks;
    private final Map<String, String> chunkKeysByTitle;

    public KnowledgeGraph(List<KnowledgeGraphNode> nodeList, List<KnowledgeGraphEdge> edgeList) {
        Map<String, KnowledgeGraphNode> nodeMap = new LinkedHashMap<>();
        Map<String, KnowledgeChunk> chunkMap = new LinkedHashMap<>();
        Map<String, String> titleToKey = new HashMap<>();
        for (KnowledgeGraphNode node : nodeList == null ? List.<KnowledgeGraphNode>of() : nodeList) {
            if (node == null || node.key() == null) {
                continue;
            }
            nodeMap.put(node.key(), node);
            if (node.isChunk()) {
                KnowledgeChunk chunk = toChunk(node);
                chunkMap.put(node.key(), chunk);
                titleToKey.put(chunk.title(), node.key());
            }
        }
        Map<String, List<KnowledgeGraphEdge>> out = new HashMap<>();
        Map<String, List<KnowledgeGraphEdge>> in = new HashMap<>();
        List<KnowledgeGraphEdge> validEdges = new ArrayList<>();
        for (KnowledgeGraphEdge edge : edgeList == null ? List.<KnowledgeGraphEdge>of() : edgeList) {
            if (edge == null || !nodeMap.containsKey(edge.fromKey()) || !nodeMap.containsKey(edge.toKey())) {
                // 端点缺失的悬空边直接丢弃：宁可少一条关联，也不返回指不回原文的路径
                continue;
            }
            validEdges.add(edge);
            out.computeIfAbsent(edge.fromKey(), key -> new ArrayList<>()).add(edge);
            in.computeIfAbsent(edge.toKey(), key -> new ArrayList<>()).add(edge);
        }
        this.nodes = Map.copyOf(nodeMap);
        this.edges = List.copyOf(validEdges);
        this.outgoing = freeze(out);
        this.incoming = freeze(in);
        this.chunks = Map.copyOf(chunkMap);
        this.chunkKeysByTitle = Map.copyOf(titleToKey);
    }

    public boolean empty() {
        return nodes.isEmpty();
    }

    public KnowledgeGraphNode node(String key) {
        return key == null ? null : nodes.get(key);
    }

    /** 切片查询：兼容带前缀的节点键、裸切片键与条目标题三种写法 */
    public KnowledgeChunk chunk(String chunkKey) {
        if (chunkKey == null) {
            return null;
        }
        KnowledgeChunk direct = chunks.get(chunkKey);
        if (direct != null) {
            return direct;
        }
        if (!chunkKey.startsWith(KnowledgeGraphNode.CHUNK_PREFIX)) {
            direct = chunks.get(KnowledgeGraphNode.CHUNK_PREFIX + chunkKey);
            if (direct != null) {
                return direct;
            }
        }
        String key = chunkKeysByTitle.get(chunkKey);
        return key == null ? null : chunks.get(key);
    }

    public KnowledgeChunk chunkByTitle(String title) {
        String key = title == null ? null : chunkKeysByTitle.get(title);
        return key == null ? null : chunks.get(key);
    }

    public Collection<KnowledgeChunk> chunks() {
        return chunks.values();
    }

    public Collection<KnowledgeGraphNode> nodes() {
        return nodes.values();
    }

    public List<KnowledgeGraphEdge> edges() {
        return edges;
    }

    /** 出边 + 入边：多跳遍历时两个方向都要走到 */
    public List<KnowledgeGraphEdge> neighbors(String key) {
        if (key == null) {
            return List.of();
        }
        List<KnowledgeGraphEdge> result = new ArrayList<>();
        result.addAll(outgoing.getOrDefault(key, List.of()));
        result.addAll(incoming.getOrDefault(key, List.of()));
        return result;
    }

    public List<KnowledgeGraphEdge> outgoing(String key) {
        return key == null ? List.of() : outgoing.getOrDefault(key, List.of());
    }

    public List<KnowledgeGraphEdge> incoming(String key) {
        return key == null ? List.of() : incoming.getOrDefault(key, List.of());
    }

    public List<KnowledgeGraphEdge> edgesBetween(String fromKey, String toKey) {
        List<KnowledgeGraphEdge> result = new ArrayList<>();
        for (KnowledgeGraphEdge edge : outgoing(fromKey)) {
            if (edge.toKey().equals(toKey)) {
                result.add(edge);
            }
        }
        return result;
    }

    /**
     * 证据片段能否在原文定位：正文/标题包含片段，或片段就是该条目的标签。
     * 路径完整性用它做最终校验，避免返回「看起来有证据、其实对不上原文」的链路。
     */
    public boolean locateEvidence(String chunkKey, String snippet) {
        if (snippet == null || snippet.isBlank()) {
            return false;
        }
        KnowledgeChunk chunk = chunk(chunkKey);
        if (chunk == null) {
            return false;
        }
        if (chunk.text().contains(snippet)) {
            return true;
        }
        return chunk.tagsOrEmpty().stream().anyMatch(tag -> tag.contains(snippet) || snippet.contains(tag));
    }

    /** 图自检：节点/边数量与关系分布，供管理端与文档引用 */
    public Map<String, Object> stats() {
        Map<String, Integer> byRelation = new LinkedHashMap<>();
        for (KnowledgeGraphEdge edge : edges) {
            byRelation.merge(edge.relation(), 1, Integer::sum);
        }
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (KnowledgeGraphNode node : nodes.values()) {
            byType.merge(node.type(), 1, Integer::sum);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("nodes", nodes.size());
        data.put("edges", edges.size());
        data.put("chunks", chunks.size());
        data.put("byType", byType);
        data.put("byRelation", byRelation);
        return data;
    }

    /** 所有出现过的实体/概念/主题名，供查询改写与验收展示 */
    public Set<String> mentionNames() {
        Set<String> names = new LinkedHashSet<>();
        for (KnowledgeGraphNode node : nodes.values()) {
            if (!node.isChunk()) {
                names.add(node.name());
            }
        }
        return names;
    }

    private static Map<String, List<KnowledgeGraphEdge>> freeze(Map<String, List<KnowledgeGraphEdge>> source) {
        Map<String, List<KnowledgeGraphEdge>> result = new HashMap<>();
        source.forEach((key, value) -> result.put(key, List.copyOf(value)));
        return Map.copyOf(result);
    }

    private static KnowledgeChunk toChunk(KnowledgeGraphNode node) {
        String title = node.name();
        return new KnowledgeChunk(title, title, node.propText("content"), node.propText("category"),
                node.propText("source"), node.propText("issuer"), node.propText("reviewedAt"),
                stringList(node.props().get("tags")), node.propText("evidenceLevel"));
    }

    private static List<String> stringList(Object value) {
        if (value instanceof Collection<?> collection) {
            List<String> result = new ArrayList<>();
            for (Object item : collection) {
                if (item != null) {
                    result.add(String.valueOf(item));
                }
            }
            return result;
        }
        return List.of();
    }
}
