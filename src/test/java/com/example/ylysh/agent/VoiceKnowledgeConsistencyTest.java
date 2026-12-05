package com.example.ylysh.agent;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 语音与文本的一致性契约：同一句话经语音预处理后，必须命中与文本端相同的知识。
 * <p>
 * 语音链路最终把规范化文本交给 {@link CareAgentService}，检索仍是
 * {@link CareKnowledgeService}；只要两边共用同一张术语表，就不会出现
 * "语音说褥疮查不到、打字压疮能查到"。
 */
@DisplayName("语音与文本知识检索一致性")
class VoiceKnowledgeConsistencyTest {

    private final CareKnowledgeService knowledge =
            new CareKnowledgeService(mock(LlmClientService.class), null, null);

    @Test
    @DisplayName("语音口语/同音转写与文本问法应命中同一条知识")
    void voiceTranscriptShouldMatchSameKnowledgeAsText() {
        Map<String, String> pairs = new LinkedHashMap<>();
        pairs.put("小铃，褥疮怎么护理", "褥疮怎么护理");
        pairs.put("那个，心衰平时要注意什么", "心衰平时要注意什么");
        pairs.put("小玲，老人脑梗有什么表现", "老人脑梗有什么表现");
        pairs.put("喂，她尿潴留了怎么办", "她尿潴留了怎么办");
        pairs.put("小铃，老人尿裤子怎么办", "老人尿裤子怎么办");

        pairs.forEach((voice, text) -> {
            String normalized = VoiceCommandParser.normalize(voice, List.of("小铃"));
            List<Map<String, Object>> voiceHits = knowledge.search(normalized, 3);
            List<Map<String, Object>> textHits = knowledge.search(text, 3);
            assertFalse(voiceHits.isEmpty(), voice + " 语音转写后应有知识命中");
            assertFalse(textHits.isEmpty(), text + " 文本端应有知识命中");
            assertEquals(textHits.get(0).get("title"), voiceHits.get(0).get("title"),
                    "语音「" + normalized + "」与文本「" + text + "」应命中同一条知识");
        });
    }

    @Test
    @DisplayName("语音知识问法应路由到 knowledge.search，与文本共用关键词全集")
    void voiceKnowledgeQuestionsShouldRouteToKnowledgeTool() {
        List<String> questions = List.of(
                "小铃，褥疮怎么护理",
                "老人心衰要注意什么",
                "脑梗有什么前兆",
                "尿潴留怎么办",
                "老人说胡话怎么回事",
                "打呼噜憋醒要查吗");

        for (String voice : questions) {
            String normalized = VoiceCommandParser.normalize(voice, List.of("小铃"));
            assertTrue(AgentIntentPlanner.tools(normalized).contains("knowledge.search"),
                    "语音「" + normalized + "」应走知识检索，实际为 "
                            + AgentIntentPlanner.tools(normalized));
        }
    }

    @Test
    @DisplayName("语音意图词表应包含术语映射中的标准词与口语别名")
    void plannerKeywordsShouldCoverLexiconAliases() {
        List<String> hints = AgentIntentPlanner.knowledgeHints();
        assertTrue(hints.contains("压疮"));
        assertTrue(hints.contains("褥疮"));
        assertTrue(hints.contains("心衰"));
        assertTrue(hints.contains("心力衰竭"));
        assertTrue(hints.contains("脑梗"));
        assertTrue(hints.contains("卒中"));
    }
}