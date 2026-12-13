package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.rag.RagChildChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * SAG2 索引构建回归：全量建库、幂等重建、按来源删除、子块纳入索引。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Sag2IndexBuilderTest {

    @TempDir
    Path tmp;

    @Mock
    private CareKnowledgeService careKnowledgeService;

    private Sag2Properties properties;
    private Sag2IndexBuilder builder;

    @BeforeEach
    void setUp() {
        properties = new Sag2Properties();
        properties.setIndexPath(tmp.resolve("builder.db").toString());
        builder = new Sag2IndexBuilder(careKnowledgeService, properties);
    }

    private static KnowledgeChunk chunk(String title, String content) {
        return new KnowledgeChunk(title, title, content, "慢病管理", "中国高血压防治指南",
                "中华医学会", "2026-11-05", List.of(), "A");
    }

    private void stubKnowledge(List<KnowledgeChunk> parents, List<RagChildChunk> children) {
        when(careKnowledgeService.library()).thenReturn(parents);
        when(careKnowledgeService.childChunks(any())).thenReturn(children);
        when(careKnowledgeService.stats()).thenReturn(Map.of("entries", parents.size()));
    }

    @Test
    @DisplayName("全量建库把知识切片写入本地索引并可检索")
    void rebuildIndexesKnowledge() {
        stubKnowledge(List.of(chunk("低血糖的处置步骤", "立即补糖并复测血糖"),
                chunk("鼻胃管固定", "每班检查固定位置")), List.of());

        Sag2IndexBuilder.Sag2BuildStats stats = builder.rebuildAll();

        assertEquals(2, stats.indexedChunks());
        assertEquals(2, builder.count());
        assertTrue(new Sag2Searcher(properties).search("低血糖").size() >= 1);
    }

    @Test
    @DisplayName("重复全量建库幂等，段落数不增长")
    void rebuildIsIdempotent() {
        stubKnowledge(List.of(chunk("低血糖", "补糖复测"), chunk("鼻胃管", "固定")),
                List.of());

        builder.rebuildAll();
        int first = builder.count();
        builder.rebuildAll();

        assertEquals(first, builder.count());
        assertEquals(2, builder.count());
    }

    @Test
    @DisplayName("按来源文档删除会清空该来源索引")
    void removeDocClearsIndex() {
        stubKnowledge(List.of(chunk("低血糖", "补糖复测")), List.of());
        builder.rebuildAll();
        assertEquals(1, builder.count());

        int removed = builder.removeDoc(Sag2IndexBuilder.DOC_CARE_KNOWLEDGE);

        assertEquals(1, removed);
        assertEquals(0, builder.count());
        assertTrue(new Sag2Searcher(properties).search("低血糖").isEmpty());
    }

    @Test
    @DisplayName("父子切分的子块同样进索引")
    void childChunksAreIndexed() {
        KnowledgeChunk parent = chunk("低血糖的处置步骤", "立即补糖并复测血糖");
        RagChildChunk child = new RagChildChunk(parent, parent.key(),
                RagChildChunk.FIELD_BODY, 0);
        stubKnowledge(List.of(parent), List.of(child));

        Sag2IndexBuilder.Sag2BuildStats stats = builder.rebuildAll();

        assertEquals(2, stats.indexedChunks());
        assertEquals(2, builder.count());
    }

    @Test
    @DisplayName("ensureIndexed 仅在索引为空时建库")
    void ensureIndexedOnlyWhenEmpty() {
        stubKnowledge(List.of(chunk("低血糖", "补糖复测")), List.of());

        assertTrue(builder.ensureIndexed(), "空库应触发建库");
        assertFalse(builder.ensureIndexed(), "已有索引不应重复建库");
    }
}
