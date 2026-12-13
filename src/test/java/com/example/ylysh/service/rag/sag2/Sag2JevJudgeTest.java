package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.service.LlmClientService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

/**
 * SAG2 JEV 判定回归：模型返回解析、超时/不可用降级、空候选短路。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Sag2JevJudgeTest {

    @Mock
    private LlmClientService llmClient;

    private static Sag2IndexStore.Sag2Hit hit(String id) {
        return new Sag2IndexStore.Sag2Hit(id, "标题" + id, "正文", id, "care-knowledge", 1.0);
    }

    private static LlmClientService.ChatResult reply(String content) {
        return new LlmClientService.ChatResult(content, List.of(), 0, 0, 10, "stop", null);
    }

    @Test
    @DisplayName("解析带前后解释文字的 JSON 数组")
    void parsesJsonWithSurroundingText() {
        String raw = "好的，判定如下：\n"
                + "[{\"chunkId\":\"a\",\"isEvidence\":true,\"confidence\":0.86,"
                + "\"keywords\":[\"减压垫\"],\"reason\":\"直接回答\"}]\n以上。";

        Sag2JevJudge.JudgeResult result = Sag2JevJudge.parse(raw, List.of(hit("a")));

        assertFalse(result.degraded());
        assertEquals(1, result.verdicts().size());
        Sag2JevJudge.Verdict verdict = result.verdicts().get("a");
        assertTrue(verdict.evidence());
        assertEquals(0.86, verdict.confidence(), 0.0001);
        assertEquals(List.of("减压垫"), verdict.keywords());
    }

    @Test
    @DisplayName("keywords 数组位于末尾时仍能完整解析（括号配平）")
    void parsesWhenKeywordsArrayIsLast() {
        String raw = "[{\"chunkId\":\"a\",\"isEvidence\":true,\"confidence\":0.8,"
                + "\"keywords\":[\"褥疮\",\"减压垫\"],\"reason\":\"ok\"}]";

        Sag2JevJudge.JudgeResult result = Sag2JevJudge.parse(raw, List.of(hit("a")));

        assertFalse(result.degraded());
        assertEquals(List.of("褥疮", "减压垫"), result.verdicts().get("a").keywords());
    }

    @Test
    @DisplayName("缺少 chunkId 时按候选顺序回填")
    void backfillsMissingChunkId() {
        String raw = "[{\"isEvidence\":true,\"confidence\":0.7}]";

        Sag2JevJudge.JudgeResult result = Sag2JevJudge.parse(raw, List.of(hit("a")));

        assertTrue(result.verdicts().containsKey("a"));
        assertTrue(result.verdicts().get("a").evidence());
    }

    @Test
    @DisplayName("兼容 evidence 字段别名")
    void acceptsEvidenceAlias() {
        String raw = "[{\"chunkId\":\"a\",\"evidence\":true,\"confidence\":0.6}]";

        Sag2JevJudge.JudgeResult result = Sag2JevJudge.parse(raw, List.of(hit("a")));

        assertTrue(result.verdicts().get("a").evidence());
    }

    @Test
    @DisplayName("无法解析的返回判为降级，不臆造判定")
    void malformedIsDegraded() {
        Sag2JevJudge.JudgeResult result = Sag2JevJudge.parse("我看不懂这个段落", List.of(hit("a")));

        assertTrue(result.degraded());
        assertTrue(result.verdicts().isEmpty());
    }

    @Test
    @DisplayName("空候选直接短路，不调用模型也不算降级")
    void emptyHitsShortCircuit() {
        Sag2JevJudge judge = new Sag2JevJudge(llmClient, new Sag2Properties());

        Sag2JevJudge.JudgeResult result = judge.judge("问题", List.of());

        assertFalse(result.degraded());
        assertTrue(result.verdicts().isEmpty());
    }

    @Test
    @DisplayName("模型不可用时按配置降级：保留全部候选，置信度 0.5")
    void degradesWhenModelUnavailable() {
        Sag2Properties properties = new Sag2Properties();
        properties.getJev().setDegradeOnFailure(true);
        when(llmClient.isAvailable()).thenReturn(false);
        Sag2JevJudge judge = new Sag2JevJudge(llmClient, properties);

        Sag2JevJudge.JudgeResult result = judge.judge("尿管怎么固定", List.of(hit("a"), hit("b")));

        assertTrue(result.degraded());
        assertEquals(2, result.verdicts().size());
        assertTrue(result.verdicts().values().stream().allMatch(Sag2JevJudge.Verdict::evidence));
        assertEquals(0.5, result.verdicts().get("a").confidence(), 0.0001);
    }

    @Test
    @DisplayName("关闭失败降级时整轮判为无效证据，交上层拒答")
    void noDegradeYieldsEmptyVerdicts() {
        Sag2Properties properties = new Sag2Properties();
        properties.getJev().setDegradeOnFailure(false);
        when(llmClient.isAvailable()).thenReturn(false);
        Sag2JevJudge judge = new Sag2JevJudge(llmClient, properties);

        Sag2JevJudge.JudgeResult result = judge.judge("尿管怎么固定", List.of(hit("a")));

        assertTrue(result.degraded());
        assertTrue(result.verdicts().isEmpty());
    }

    @Test
    @DisplayName("模型可用且返回合法判定时不降级")
    void parsesModelReply() {
        Sag2Properties properties = new Sag2Properties();
        when(llmClient.isAvailable()).thenReturn(true);
        when(llmClient.chat(anyList(), anyList(), anyDouble(), anyBoolean()))
                .thenReturn(reply("[{\"chunkId\":\"a\",\"isEvidence\":true,\"confidence\":0.9,"
                        + "\"keywords\":[\"固定\"],\"reason\":\"ok\"}]"));
        Sag2JevJudge judge = new Sag2JevJudge(llmClient, properties);

        Sag2JevJudge.JudgeResult result = judge.judge("尿管怎么固定", List.of(hit("a")));

        assertFalse(result.degraded());
        assertTrue(result.verdicts().get("a").evidence());
        assertEquals(List.of("固定"), result.verdicts().get("a").keywords());
    }
}
