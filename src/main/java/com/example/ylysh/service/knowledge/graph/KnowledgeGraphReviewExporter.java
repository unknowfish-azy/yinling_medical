package com.example.ylysh.service.knowledge.graph;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 待复核导出：把模型增强中需要人工确认的节点与边整理成抽查清单。
 * <p>
 * 导出范围与验收口径一一对应：
 * <ul>
 *     <li>节点：{@code props.source=llm} 且 {@code props.needsReview=true}，即与词表别名存在包含关系、
 *         不自动合并的实体，需人工确认是否并入词表；</li>
 *     <li>边：{@code props.source=llm} 且缺少原文证据片段，或相互作用被降级为共现的模型边。</li>
 * </ul>
 * 数据取自内存图（与检索实际使用的图一致），不额外查库；导出只做只读整理，不改变图状态。
 */
@Component
@RequiredArgsConstructor
public class KnowledgeGraphReviewExporter {

    /** 节点待复核：与词表别名存在包含关系，需人工确认是否合并 */
    public static final String REASON_NEEDS_REVIEW = "needsReview";
    /** 边待复核：模型声明的相互作用缺少同句线索词，已降级为共现 */
    public static final String REASON_DOWNGRADED = "downgraded";
    /** 边待复核：缺少原文证据片段，无法回指原文 */
    public static final String REASON_NO_EVIDENCE = "noEvidence";

    private static final String CSV_HEADER = "类型,主体键,主体名,关系,客体键,切片,证据片段,原因";

    private final KnowledgeGraphStore graphStore;

    /** 收集待复核清单：节点与边分开，另给模型边总量与无证据边计数供对账 */
    public ReviewReport collect() {
        KnowledgeGraph graph = graphStore.graph();
        List<ReviewNode> nodes = new ArrayList<>();
        List<ReviewEdge> edges = new ArrayList<>();
        int llmNodes = 0;
        int llmEdges = 0;
        int noEvidenceEdges = 0;
        for (KnowledgeGraphNode node : graph.nodes()) {
            if (!isLlm(node.props())) {
                continue;
            }
            llmNodes++;
            if (!needsReview(node)) {
                continue;
            }
            KnowledgeGraphEdge mentions = firstMentionsEdge(graph, node.key());
            nodes.add(new ReviewNode(node.key(), node.name(), node.type(),
                    mentions == null ? "" : mentions.chunkKey(),
                    mentions == null ? "" : mentions.snippet(),
                    REASON_NEEDS_REVIEW));
        }
        for (KnowledgeGraphEdge edge : graph.edges()) {
            if (!isLlm(edge.props())) {
                continue;
            }
            llmEdges++;
            String reason = reviewReason(edge);
            if (REASON_NO_EVIDENCE.equals(reason)) {
                noEvidenceEdges++;
            }
            if (reason != null) {
                edges.add(new ReviewEdge(edge.fromKey(), edge.toKey(), edge.relation(),
                        edge.chunkKey(), edge.snippet(), reason));
            }
        }
        return new ReviewReport(nodes, edges, llmNodes, llmEdges, noEvidenceEdges);
    }

    /** 导出为 CSV：带 BOM 便于 Excel 直接打开，节点与边统一列，空值留空 */
    public String toCsv(ReviewReport report) {
        StringBuilder csv = new StringBuilder();
        csv.append('\uFEFF');
        csv.append(CSV_HEADER).append('\n');
        for (ReviewNode node : report.nodes()) {
            csv.append("待复核节点,")
                    .append(cell(node.key())).append(',')
                    .append(cell(node.name())).append(',')
                    .append(cell("")).append(',')
                    .append(cell("")).append(',')
                    .append(cell(node.chunkKey())).append(',')
                    .append(cell(node.snippet())).append(',')
                    .append(cell(node.reason())).append('\n');
        }
        for (ReviewEdge edge : report.edges()) {
            csv.append("待复核边,")
                    .append(cell(edge.fromKey())).append(',')
                    .append(cell("")).append(',')
                    .append(cell(edge.relation())).append(',')
                    .append(cell(edge.toKey())).append(',')
                    .append(cell(edge.chunkKey())).append(',')
                    .append(cell(edge.snippet())).append(',')
                    .append(cell(edge.reason())).append('\n');
        }
        return csv.toString();
    }

    /** 节点与词表别名存在包含关系时不自动合并，标记待人工确认 */
    private static boolean needsReview(KnowledgeGraphNode node) {
        return "true".equalsIgnoreCase(node.propText("needsReview"));
    }

    /** 边的复核原因：先判证据缺失（更严重），再判相互作用降级 */
    private static String reviewReason(KnowledgeGraphEdge edge) {
        if (edge.snippet() == null || edge.snippet().isBlank()) {
            return REASON_NO_EVIDENCE;
        }
        return "true".equalsIgnoreCase(propText(edge.props(), "downgraded"))
                ? REASON_DOWNGRADED : null;
    }

    /** 该节点的 MENTIONS 边：用于给待复核节点补上切片与证据片段 */
    private static KnowledgeGraphEdge firstMentionsEdge(KnowledgeGraph graph, String nodeKey) {
        for (KnowledgeGraphEdge edge : graph.outgoing(nodeKey)) {
            if (KnowledgeGraphEdge.MENTIONS.equals(edge.relation())
                    && edge.toKey().startsWith(KnowledgeGraphNode.CHUNK_PREFIX)) {
                return edge;
            }
        }
        return null;
    }

    private static boolean isLlm(Map<String, Object> props) {
        return props != null && "llm".equals(props.get("source"));
    }

    private static String propText(Map<String, Object> props, String key) {
        Object value = props == null ? null : props.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    /** CSV 单元格转义：含逗号、引号或换行时加引号并翻倍内部引号 */
    private static String cell(String value) {
        String text = value == null ? "" : value;
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    /** 待复核清单：节点与边分开，数量为模型边总量与无证据边计数 */
    public record ReviewReport(List<ReviewNode> nodes, List<ReviewEdge> edges,
                               int llmNodes, int llmEdges, int noEvidenceEdges) {

        public ReviewReport {
            nodes = nodes == null ? List.of() : List.copyOf(nodes);
            edges = edges == null ? List.of() : List.copyOf(edges);
        }

        public int pendingCount() {
            return nodes.size() + edges.size();
        }
    }

    /** 待复核节点：主体为节点键，切片与证据取自其 MENTIONS 边 */
    public record ReviewNode(String key, String name, String type, String chunkKey,
                             String snippet, String reason) {
    }

    /** 待复核边：主体为起点，客体为终点，原因标名降级或缺证据 */
    public record ReviewEdge(String fromKey, String toKey, String relation, String chunkKey,
                             String snippet, String reason) {
    }
}
