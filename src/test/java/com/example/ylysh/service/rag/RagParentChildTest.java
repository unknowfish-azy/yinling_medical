package com.example.ylysh.service.rag;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 父子索引回归：切片粒度（标题 / 正文句窗 / 常见问法）、开关退化（1:1）、命中后按父条目聚合回填全文。
 */
class RagParentChildTest {

    private CareKnowledgeService knowledge;

    @BeforeEach
    void setUp() {
        knowledge = new CareKnowledgeService(mock(LlmClientService.class), null, null);
    }

    private static KnowledgeChunk chunk(String key, String title, String content) {
        return new KnowledgeChunk(key, title, content, "管路护理", "来源", "机构", "2026-11-05",
                List.of(), "A");
    }

    @Test
    @DisplayName("整库切分：每条都有标题与正文子块，问法只放原文，父键全部可回填")
    void splitsLibraryIntoFieldChildren() {
        List<KnowledgeChunk> library = knowledge.library();
        assertFalse(library.isEmpty());

        List<RagChildChunk> children = knowledge.childChunks(library);

        Set<String> parentKeys = new LinkedHashSet<>();
        library.forEach(parent -> parentKeys.add(parent.key()));
        assertTrue(children.size() > library.size() * 2, "标题 + 正文至少每条约两片");
        assertTrue(children.stream().allMatch(child -> parentKeys.contains(child.parentKey())));
        assertTrue(children.stream().anyMatch(child -> RagChildChunk.FIELD_TITLE.equals(child.field())));
        assertTrue(children.stream().anyMatch(child -> RagChildChunk.FIELD_BODY.equals(child.field())));

        List<RagChildChunk> questions = children.stream()
                .filter(child -> RagChildChunk.FIELD_QUESTION.equals(child.field())).toList();
        assertFalse(questions.isEmpty(), "knowledge-index.json 中的常见问法应切出问法子块");
        for (RagChildChunk question : questions) {
            // 问法子块只放问题原文，避免父标题稀释口语问法语义
            assertEquals(question.chunk().content(), question.text());
        }
        // 子块键必须唯一，否则重建时互相覆盖
        assertEquals(children.size(), children.stream().map(child -> child.chunk().key()).distinct().count());
    }

    @Test
    @DisplayName("关闭父子切分后退化为 1:1，键与正文保持不变，存量向量可直接复用")
    void disabledFlagFallsBackToOneToOne() {
        ReflectionTestUtils.setField(knowledge, "parentChildEnabled", false);
        List<KnowledgeChunk> library = knowledge.library();

        List<RagChildChunk> children = knowledge.childChunks(library);

        assertEquals(library.size(), children.size());
        for (int i = 0; i < library.size(); i++) {
            assertEquals(library.get(i).key(), children.get(i).chunk().key());
            assertEquals(library.get(i).key(), children.get(i).parentKey());
            assertEquals(library.get(i).text(), children.get(i).text());
        }
    }

    @Test
    @DisplayName("超长正文按句子边界拆句窗，不硬切断单句")
    void longContentSplitsBySentence() {
        ReflectionTestUtils.setField(knowledge, "pdrSplitThreshold", 40);
        ReflectionTestUtils.setField(knowledge, "pdrMaxChildChars", 40);
        ReflectionTestUtils.setField(knowledge, "pdrQuestionChildren", false);
        String content = "翻身拍背。".repeat(30);
        KnowledgeChunk parent = chunk("压疮护理", "压疮护理", content);

        List<RagChildChunk> body = knowledge.childChunks(List.of(parent)).stream()
                .filter(child -> RagChildChunk.FIELD_BODY.equals(child.field())).toList();

        assertTrue(body.size() > 1, "超过阈值的正文应拆成多个句窗");
        List<String> windows = new ArrayList<>();
        body.forEach(child -> windows.add(child.chunk().content()));
        assertEquals(String.join("", windows).replace(" ", ""), content);
        for (String window : windows) {
            assertTrue(window.length() <= 40 || window.equals("翻身拍背。"), "句窗不应在句子中间截断：" + window);
        }
    }

    @Test
    @DisplayName("语义召回按父条目聚合：同父多子块只出一条，回填父全文，分数取最高子块")
    void searchAggregatesChildrenByParent() {
        KnowledgeVectorStore store = new KnowledgeVectorStore(null, null, null, null);
        KnowledgeChunk parent = chunk("鼻胃管固定", "鼻胃管固定", "每天检查胶布固定情况，松动渗液及时更换。");
        KnowledgeChunk titleChild = new KnowledgeChunk("鼻胃管固定#title0", "鼻胃管固定", "鼻胃管固定",
                parent.category(), parent.source(), parent.issuer(), parent.reviewedAt(), parent.tagsOrEmpty(),
                parent.evidenceLevel());
        KnowledgeChunk questionChild = new KnowledgeChunk("鼻胃管固定#question0", "鼻胃管固定", "管子松了怎么办",
                parent.category(), parent.source(), parent.issuer(), parent.reviewedAt(), parent.tagsOrEmpty(),
                parent.evidenceLevel());
        store.seedChildren(
                List.of(new RagChildChunk(titleChild, parent.key(), RagChildChunk.FIELD_TITLE, 0),
                        new RagChildChunk(questionChild, parent.key(), RagChildChunk.FIELD_QUESTION, 0)),
                List.of(new double[]{0.8, 0.6}, new double[]{1, 0}),
                Map.of(parent.key(), parent));

        List<KnowledgeVectorStore.ScoredChunk> hits = store.search(new double[]{1, 0}, 5);
        assertEquals(1, hits.size(), "同一父条目的两个子块只能出一条");
        assertEquals("每天检查胶布固定情况，松动渗液及时更换。", hits.get(0).chunk().content());
        assertEquals(1.0, hits.get(0).score(), 0.0001);

        List<KnowledgeVectorStore.RetrievedChunk> detailed = store.searchDetailed(new double[]{1, 0}, 5);
        assertEquals(RagChildChunk.FIELD_QUESTION, detailed.get(0).field());
        assertEquals("鼻胃管固定#question0", detailed.get(0).child().key());
        assertEquals(parent.key(), detailed.get(0).parentKey());
        assertEquals(1, ((Number) store.stats().get("parents")).intValue());
    }

    @Test
    @DisplayName("没有子块的存量父行仍可检索，升级后行为不变")
    void legacyParentRowsStaySearchable() {
        KnowledgeVectorStore store = new KnowledgeVectorStore(null, null, null, null);
        store.seed(List.of(chunk("翻身拍背", "翻身拍背", "两小时翻身一次。")),
                List.of(new double[]{1, 0}));

        List<KnowledgeVectorStore.ScoredChunk> hits = store.search(new double[]{1, 0}, 3);

        assertEquals(1, hits.size());
        assertEquals("翻身拍背", hits.get(0).chunk().title());
        assertEquals(1, ((Number) store.stats().get("parents")).intValue());
    }
}
