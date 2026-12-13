package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.example.ylysh.service.rag.RagQueryPlanner;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * SAG2 多跳检索回归：中文换序短词召回、JEV 扩词驱动的多跳、空库兜底。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Sag2RetrievalTest {

    @TempDir
    Path tmp;

    @Mock
    private CareKnowledgeService knowledge;

    @Mock
    private LlmClientService llmClient;

    private Sag2Properties properties;
    private Sag2Retrieval retrieval;

    @BeforeEach
    void setUp() {
        properties = new Sag2Properties();
        properties.setIndexPath(tmp.resolve("retrieval.db").toString());
        when(knowledge.lexiconSnapshot()).thenReturn(KnowledgeLexicon.defaults());
        when(knowledge.stats()).thenReturn(Map.of("entries", 0));
        when(knowledge.childChunks(any())).thenReturn(List.of());

        Sag2IndexBuilder builder = new Sag2IndexBuilder(knowledge, properties);
        retrieval = new Sag2Retrieval(properties, builder, new Sag2Searcher(properties),
                new Sag2JevJudge(llmClient, properties), new Sag2Ranker(properties),
                new Sag2AdaptiveTuner(properties), knowledge);
    }

    private static KnowledgeChunk chunk(String title, String content) {
        return new KnowledgeChunk(title, title, content, "管路护理", "共识", "学会",
                "2026-11-05", List.of(), "A");
    }

    private void index(KnowledgeChunk... chunks) {
        when(knowledge.library()).thenReturn(List.of(chunks));
        new Sag2IndexBuilder(knowledge, properties).rebuildAll();
    }

    private static RagQueryPlanner.Plan plan(String query) {
        return new RagQueryPlanner.Plan(true, "测试", List.of(query), List.of(), "test");
    }

    @Test
    @DisplayName("换序短词问题仍能召回：尿管如何固定 → 尿管固定方法")
    void recallsReorderedShortQuery() {
        index(chunk("鼻胃管固定", "翻身前确认鼻胃管固定、无牵拉。"),
                chunk("尿管固定方法", "尿管固定于大腿内侧，保持低于膀胱水平。"));
        when(llmClient.isAvailable()).thenReturn(false);

        Sag2Retrieval.Sag2SearchResult result = retrieval.retrieve("尿管如何固定", plan("尿管如何固定"));

        assertFalse(result.evidences().isEmpty(), "二元组补召回应捞回换序表述");
        assertTrue(result.evidences().get(0).hit().title().contains("尿管固定方法"),
                "最相关段落应是「尿管固定方法」，实际：" + result.evidences().get(0).hit().title());
        assertTrue(result.jevDegraded(), "模型不可用应留痕降级");
        assertEquals("small", result.scale());
    }

    @Test
    @DisplayName("JEV 扩词驱动第二跳：压疮 → 褥疮 同义段落")
    void multiHopViaJevExpansion() {
        index(chunk("压疮的预防", "每两小时翻身一次，使用减压垫，保持皮肤清洁干燥。"),
                chunk("褥疮伤口换药", "褥疮伤口需由护士按无菌操作换药。"));
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble(), anyBoolean())).thenAnswer(invocation -> {
            List<Map<String, Object>> messages = invocation.getArgument(0);
            String prompt = String.valueOf(messages.get(messages.size() - 1).get("content"));
            List<String> ids = new ArrayList<>();
            Matcher matcher = Pattern.compile("\\[([^\\[\\]\"]+)\\]").matcher(prompt);
            while (matcher.find()) {
                ids.add(matcher.group(1));
            }
            StringBuilder json = new StringBuilder("[");
            for (int i = 0; i < ids.size(); i++) {
                if (i > 0) {
                    json.append(',');
                }
                json.append("{\"chunkId\":\"").append(ids.get(i))
                        .append("\",\"isEvidence\":true,\"confidence\":0.9,\"keywords\":[\"褥疮\",\"减压垫\"],\"reason\":\"ok\"}");
            }
            return new LlmClientService.ChatResult(json.append(']').toString(),
                    List.of(), 0, 0, 10, "stop", null);
        });

        Sag2Retrieval.Sag2SearchResult result = retrieval.retrieve("压疮怎么预防", plan("压疮怎么预防"));

        assertTrue(result.rounds() >= 2, "应发生第二跳，实际轮数：" + result.rounds());
        assertTrue(result.expandedKeywords().contains("褥疮"), "应抽取出同义扩词");
        assertTrue(result.evidences().stream().anyMatch(e -> e.hit().title().contains("褥疮")),
                "第二跳应召回「褥疮伤口换药」");
        assertFalse(result.jevDegraded());
    }

    @Test
    @DisplayName("空知识库不抛异常，返回空证据")
    void emptyKnowledgeReturnsEmpty() {
        index();

        Sag2Retrieval.Sag2SearchResult result = retrieval.retrieve("尿管如何固定", plan("尿管如何固定"));

        assertTrue(result.evidences().isEmpty());
        assertEquals(0, result.chunkCount());
    }

    @Test
    @DisplayName("返回证据不超过 topK")
    void respectsTopK() {
        index(chunk("尿管固定方法", "固定于大腿内侧。"),
                chunk("鼻胃管固定", "每班检查固定。"),
                chunk("导尿管护理", "保持密闭引流。"));
        properties.setTopK(2);
        when(llmClient.isAvailable()).thenReturn(false);

        Sag2Retrieval.Sag2SearchResult result = retrieval.retrieve("导管固定", plan("导管固定"));

        assertTrue(result.evidences().size() <= 2, "证据条数应受 topK 约束");
    }
}
