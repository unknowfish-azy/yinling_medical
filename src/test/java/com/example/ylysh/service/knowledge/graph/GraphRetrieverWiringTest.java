package com.example.ylysh.service.knowledge.graph;

import com.example.ylysh.service.knowledge.KnowledgeChunk;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 装配契约回归：{@link GraphRetriever} 同时有无参关闭态构造器与带参生产构造器，
 * 若生产构造器缺少 {@code @Autowired}，Spring 会选中无参构造器，导致 {@code store} 为 null，
 * 图谱检索在线上恒为空、而离线单测（手动 new）全绿。
 * <p>
 * 本测试用最小容器复现 Spring 的选择过程，不依赖数据库，专门锁死该缺陷。
 */
class GraphRetrieverWiringTest {

    @Test
    @DisplayName("Spring 装配：注入的检索器必须持有存储层，且能完成实体链接与切片命中")
    void springInjectionKeepsStore() {
        KnowledgeChunk chunk = new KnowledgeChunk("抗凝药出血时怎么办", "抗凝药出血时怎么办",
                "华法林与阿司匹林同服会增加出血风险。", "用药安全", "《抗凝指南》", "中华医学会",
                "2026-01-01", List.of("出血"), "B");
        KnowledgeGraphNode entity = KnowledgeGraphNode.entity("华法林", "抗凝药",
                List.of("华法林"), Map.of("weight", 18));
        KnowledgeGraphNode node = new KnowledgeGraphNode(KnowledgeGraphNode.CHUNK_PREFIX + chunk.key(),
                KnowledgeGraphNode.TYPE_CHUNK, chunk.title(), chunk.category(), List.of(chunk.title()),
                Map.of("content", chunk.content()), "");
        KnowledgeGraph graph = new KnowledgeGraph(List.of(entity, node), List.of(
                new KnowledgeGraphEdge(entity.key(), node.key(), KnowledgeGraphEdge.MENTIONS, 1.0,
                        chunk.key(), "华法林与阿司匹林同服会增加出血风险。", 0, 3, "", Map.of())));

        KnowledgeGraphStore store = mock(KnowledgeGraphStore.class);
        when(store.ready()).thenReturn(true);
        when(store.graph()).thenReturn(graph);

        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(KnowledgeGraphStore.class, () -> store);
            context.register(GraphRetriever.class);
            context.refresh();

            GraphRetriever retriever = context.getBean(GraphRetriever.class);
            assertTrue(retriever.ready(), "注入后的检索器应可用：store 非空且 care.rag.graph.enabled 默认开启");
            GraphRetriever.Result result = retriever.search("华法林出血怎么办", 4);
            assertFalse(result.empty(), "装配正确时图谱检索应命中切片");
            assertEquals(List.of("华法林"), result.seedNames(), "实体链接应命中图节点别名");
        }
    }
}