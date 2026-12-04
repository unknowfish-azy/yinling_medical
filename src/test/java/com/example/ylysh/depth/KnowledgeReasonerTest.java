package com.example.ylysh.depth;

import com.example.ylysh.kg.CareKnowledgeGraph;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 知识推理：相互作用、重复用药、风险叠加、知识缺口与未收录药物。
 */
class KnowledgeReasonerTest {

    private static CareKnowledgeGraph.Node drug(String name) {
        return new CareKnowledgeGraph.Node(CareKnowledgeGraph.drugKey(name),
                CareKnowledgeGraph.TYPE_DRUG, name, "测试药", 1);
    }

    private static CareKnowledgeGraph.Node category(String name) {
        return new CareKnowledgeGraph.Node("cat:" + name,
                CareKnowledgeGraph.TYPE_CATEGORY, name, "药理类别", 1);
    }

    private static CareKnowledgeGraph.Graph graph(List<CareKnowledgeGraph.Node> nodes,
                                                 List<CareKnowledgeGraph.Edge> edges) {
        return new CareKnowledgeGraph.Graph(nodes, edges);
    }

    private static CareKnowledgeGraph.Edge edge(String from, String to, String relation,
                                                String detail, int weight) {
        return new CareKnowledgeGraph.Edge(from, to, relation, detail, weight);
    }

    private static List<CareKnowledgeGraph.Edge> baseEdges() {
        List<CareKnowledgeGraph.Edge> edges = new ArrayList<>();
        edges.add(edge(CareKnowledgeGraph.drugKey("阿司匹林"), "cat:抗血小板",
                CareKnowledgeGraph.REL_BELONGS_TO, null, 1));
        edges.add(edge(CareKnowledgeGraph.drugKey("华法林"), "cat:抗凝",
                CareKnowledgeGraph.REL_BELONGS_TO, null, 1));
        edges.add(edge(CareKnowledgeGraph.drugKey("阿司匹林"), "caution:出血风险",
                CareKnowledgeGraph.REL_CAUTION, "注意出血倾向", 1));
        edges.add(edge(CareKnowledgeGraph.drugKey("华法林"), "caution:出血风险",
                CareKnowledgeGraph.REL_CAUTION, "注意出血倾向", 1));
        edges.add(edge(CareKnowledgeGraph.drugKey("阿司匹林"), CareKnowledgeGraph.drugKey("华法林"),
                CareKnowledgeGraph.REL_INTERACTS, "出血风险增加：合用需监测", 3));
        edges.add(edge(CareKnowledgeGraph.drugKey("阿司匹林"), "timing:餐后",
                CareKnowledgeGraph.REL_TAKE_AT, "餐后", 1));
        return edges;
    }

    private static List<CareKnowledgeGraph.Node> baseNodes() {
        List<CareKnowledgeGraph.Node> nodes = new ArrayList<>();
        nodes.add(drug("阿司匹林"));
        nodes.add(drug("华法林"));
        nodes.add(category("抗血小板"));
        nodes.add(category("抗凝"));
        nodes.add(new CareKnowledgeGraph.Node("caution:出血风险",
                CareKnowledgeGraph.TYPE_CAUTION, "出血风险", "注意出血倾向", 1));
        nodes.add(new CareKnowledgeGraph.Node("timing:餐后",
                CareKnowledgeGraph.TYPE_TIMING, "餐后", "给药时机", 1));
        return nodes;
    }

    @Test
    void shouldDetectInteractionStackAndKnowledgeGap() {
        KnowledgeReasoner.Result result =
                KnowledgeReasoner.reason(graph(baseNodes(), baseEdges()), List.of("阿司匹林", "华法林"));

        assertEquals(2, result.drugCount());
        assertEquals("high", result.riskLevel());
        assertTrue(result.conflicts().stream().anyMatch(c -> "INTERACTION".equals(c.type())
                && "high".equals(c.level())));
        assertTrue(result.conflicts().stream().anyMatch(c -> "RISK_STACK".equals(c.type())));
        // 华法林没有给药时机 → 知识缺口，不能当作"没有要求"
        assertTrue(result.conflicts().stream().anyMatch(c -> "KNOWLEDGE_GAP".equals(c.type())
                && c.drugs().contains("华法林")));
        assertFalse(result.paths().isEmpty(), "应给出多跳推理路径");
        assertTrue(result.text().contains("推理路径"));
    }

    @Test
    void shouldDetectDuplicateTherapyInSameCategory() {
        List<CareKnowledgeGraph.Node> nodes = baseNodes();
        nodes.add(drug("氯吡格雷"));
        List<CareKnowledgeGraph.Edge> edges = baseEdges();
        edges.add(edge(CareKnowledgeGraph.drugKey("氯吡格雷"), "cat:抗血小板",
                CareKnowledgeGraph.REL_BELONGS_TO, null, 1));
        edges.add(edge(CareKnowledgeGraph.drugKey("氯吡格雷"), "timing:餐后",
                CareKnowledgeGraph.REL_TAKE_AT, "餐后", 1));

        KnowledgeReasoner.Result result =
                KnowledgeReasoner.reason(graph(nodes, edges), List.of("阿司匹林", "氯吡格雷"));
        assertTrue(result.conflicts().stream().anyMatch(c -> "DUPLICATE_THERAPY".equals(c.type())
                && c.drugs().contains("阿司匹林") && c.drugs().contains("氯吡格雷")));
    }

    @Test
    void unresolvedDrugShouldBeReportedNotSilentlyIgnored() {
        KnowledgeReasoner.Result result =
                KnowledgeReasoner.reason(graph(baseNodes(), baseEdges()), List.of("不存在的药"));
        assertEquals(0, result.drugCount());
        assertTrue(result.note().contains("未能在知识库定位"));
        assertTrue(result.note().contains("不代表可以同服"));
    }

    @Test
    void emptyGraphShouldReturnNoneWithoutThrowing() {
        KnowledgeReasoner.Result result =
                KnowledgeReasoner.reason(graph(List.of(), List.of()), List.of("阿司匹林"));
        assertEquals("none", result.riskLevel());
        assertTrue(result.paths().isEmpty());
    }

    @Test
    void cleanSingleDrugShouldStillWarnThatSilenceIsNotSafety() {
        List<CareKnowledgeGraph.Node> nodes = List.of(drug("二甲双胍"), category("双胍类"),
                new CareKnowledgeGraph.Node("timing:餐后", CareKnowledgeGraph.TYPE_TIMING, "餐后", "给药时机", 1));
        List<CareKnowledgeGraph.Edge> edges = List.of(
                edge(CareKnowledgeGraph.drugKey("二甲双胍"), "cat:双胍类",
                        CareKnowledgeGraph.REL_BELONGS_TO, null, 1),
                edge(CareKnowledgeGraph.drugKey("二甲双胍"), "timing:餐后",
                        CareKnowledgeGraph.REL_TAKE_AT, "餐后", 1));

        KnowledgeReasoner.Result result = KnowledgeReasoner.reason(graph(nodes, edges), List.of("二甲双胍"));
        assertEquals("none", result.riskLevel());
        assertTrue(result.text().contains("不等于绝对安全"));
        assertFalse(result.note().isBlank());
    }
}
