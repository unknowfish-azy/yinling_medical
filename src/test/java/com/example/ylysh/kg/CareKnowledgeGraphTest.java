package com.example.ylysh.kg;

import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.service.DrugInteractionService.InteractionRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("用药知识图谱：节点去重、关系正确、按关键性截断")
class CareKnowledgeGraphTest {

    private DrugMaster drug(String name, String category, String meal, String criticality,
                            String renalNote, String... aliases) {
        DrugMaster row = new DrugMaster();
        row.setGenericName(name);
        row.setIngredient(name);
        row.setAliases(aliases.length == 0 ? name : String.join(",", aliases));
        row.setCategory(category);
        row.setMealAdvice(meal);
        row.setCriticality(criticality);
        row.setRenalNote(renalNote);
        return row;
    }

    private InteractionRule rule(String level, String category, List<String> a, List<String> b) {
        return new InteractionRule(level, category, "联用风险说明", "处置建议", a, b);
    }

    @Test
    @DisplayName("药、类别、给药时机、特殊人群四类节点都生成，边方向正确")
    void buildsAllNodeTypes() {
        List<DrugMaster> drugs = List.of(
                drug("阿司匹林", "抗血小板", "餐后", "L1", "eGFR<30 需减量", "拜阿司匹灵"));
        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(drugs, List.of(), 0);
        Map<String, CareKnowledgeGraph.Node> nodes = graph.nodes().stream()
                .collect(Collectors.toMap(CareKnowledgeGraph.Node::key, Function.identity()));

        assertTrue(nodes.containsKey("drug:阿司匹林"));
        assertTrue(nodes.containsKey("cat:抗血小板"));
        assertTrue(nodes.containsKey("timing:餐后"));
        assertTrue(nodes.containsKey("caution:肾功能不全"));
        assertEquals(CareKnowledgeGraph.TYPE_TIMING, nodes.get("timing:餐后").type());

        assertTrue(graph.edges().stream().anyMatch(e ->
                e.source().equals("drug:阿司匹林") && e.target().equals("cat:抗血小板")
                        && e.relation().equals(CareKnowledgeGraph.REL_BELONGS_TO)));
        assertTrue(graph.edges().stream().anyMatch(e ->
                e.source().equals("drug:阿司匹林") && e.target().equals("timing:餐后")));
    }

    @Test
    @DisplayName("别名归一到同一个药：拜阿司匹灵不会变成第二个节点")
    void aliasResolved() {
        List<DrugMaster> drugs = List.of(
                drug("阿司匹林", "抗血小板", "餐后", "L1", null, "拜阿司匹灵"));
        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(drugs, List.of(
                rule("high", "出血风险", List.of("拜阿司匹灵"), List.of("华法林"))), 0);
        assertEquals(1, graph.nodes().stream()
                .filter(n -> CareKnowledgeGraph.TYPE_DRUG.equals(n.type())).count());
    }

    @Test
    @DisplayName("药—药风险边按规则生成，权重随风险等级")
    void interactionEdge() {
        List<DrugMaster> drugs = List.of(
                drug("阿司匹林", "抗血小板", "餐后", "L1", null, "拜阿司匹灵"),
                drug("华法林", "抗凝", "不限", "L1", null, "华法令"));
        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(drugs, List.of(
                rule("high", "出血风险", List.of("阿司匹林", "拜阿司匹灵"), List.of("华法林", "华法令"))), 0);

        CareKnowledgeGraph.Edge edge = graph.edges().stream()
                .filter(e -> e.relation().equals(CareKnowledgeGraph.REL_INTERACTS))
                .findFirst().orElse(null);
        assertNotNull(edge);
        assertEquals(3, edge.weight());
        assertEquals("drug:阿司匹林", edge.source());
        assertEquals("drug:华法林", edge.target());
    }

    @Test
    @DisplayName("规则另一侧不是药（西柚）时挂到「其他」节点，而不是凭空造个药")
    void nonDrugSideBecomesOther() {
        List<DrugMaster> drugs = List.of(
                drug("硝苯地平", "降压", "不限", "L2", null));
        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(drugs, List.of(
                rule("medium", "血压过低", List.of("硝苯地平"), List.of("西柚"))), 0);

        CareKnowledgeGraph.Node other = graph.nodes().stream()
                .filter(n -> CareKnowledgeGraph.TYPE_OTHER.equals(n.type()))
                .findFirst().orElse(null);
        assertNotNull(other);
        assertEquals("西柚", other.label());
        assertEquals(1, graph.nodes().stream()
                .filter(n -> CareKnowledgeGraph.TYPE_DRUG.equals(n.type())).count());
    }

    @Test
    @DisplayName("按关键性截断：L1 优先，超出部分不进入图谱")
    void limitKeepsCriticalDrugs() {
        List<DrugMaster> drugs = List.of(
                drug("低风险药", "其他", "不限", "L3", null),
                drug("关键药", "抗凝", "不限", "L1", null),
                drug("常规药", "降压", "不限", "L2", null));
        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(drugs, List.of(), 2);
        List<String> names = graph.nodes().stream()
                .filter(n -> CareKnowledgeGraph.TYPE_DRUG.equals(n.type()))
                .map(CareKnowledgeGraph.Node::label).toList();
        assertEquals(List.of("关键药", "常规药"), names);
    }

    @Test
    @DisplayName("节点 weight 取度数：连得多的药画得大")
    void weightIsDegree() {
        List<DrugMaster> drugs = List.of(drug("阿司匹林", "抗血小板", "餐后", "L1", "肾注意"));
        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(drugs, List.of(), 0);
        CareKnowledgeGraph.Node node = graph.nodes().stream()
                .filter(n -> n.key().equals("drug:阿司匹林")).findFirst().orElseThrow();
        assertTrue(node.weight() >= 3);
    }

    @Test
    @DisplayName("没有类别/时机时不生成空节点")
    void skipsBlankAttributes() {
        DrugMaster blank = new DrugMaster();
        blank.setGenericName("无名药");
        CareKnowledgeGraph.Graph graph = CareKnowledgeGraph.build(List.of(blank), List.of(), 0);
        assertEquals(1, graph.nodes().size());
        assertTrue(graph.edges().isEmpty());
        assertFalse(graph.nodes().get(0).detail().contains("null"));
    }
}
