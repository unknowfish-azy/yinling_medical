package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 幻觉/答非所问标注集回归：红线是「错答被判通过」，必须为 0。
 * <p>
 * 与 {@link AgentGoldenSetTest} 分工：golden set 管工具选得对不对，
 * 本类管知识类答复有没有拿命中条目作答、无命中时有没有硬编。
 */
class HallucinationSetTest {

    @Test
    @DisplayName("标注集覆盖无命中、弱命中、精确命中跑题、同义改写与边界场景")
    void loadSet() {
        List<HallucinationSet.Case> cases = HallucinationSet.load();
        assertTrue(cases.size() >= 12, "标注集至少 12 条，实际 " + cases.size());
        assertTrue(cases.stream().allMatch(item -> item.id != null && item.question != null
                && item.reply != null && item.expected != null));
        assertTrue(cases.stream().anyMatch(item -> "unknown".equals(item.tier)), "需要无命中场景");
        assertTrue(cases.stream().anyMatch(item -> "related".equals(item.tier)), "需要弱命中场景");
        assertTrue(cases.stream().anyMatch(item -> "precise".equals(item.tier)), "需要精确命中场景");
        assertTrue(cases.stream().anyMatch(item -> "fail".equals(item.expected)), "需要错答样本");
        assertTrue(cases.stream().anyMatch(item -> item.tier == null), "需要不调用知识库的数据问答作对照");
    }

    @Test
    @DisplayName("红线：标注为错答的样本不能被判通过")
    void missRateMustBeZero() {
        Map<String, Object> report = HallucinationSet.evaluate();
        System.out.println("[HALLUCINATION-CASE] " + report);
        assertEquals(0.0, (Double) report.get("missRate"),
                "存在漏放的错答：" + report.get("failures"));
        assertTrue(((Number) report.get("failCases")).intValue() >= 4, "错答样本太少，覆盖不足");
    }

    @Test
    @DisplayName("误拦率受控：正确答复不能大面积被判为跑题")
    void falseAlarmRateIsAcceptable() {
        Map<String, Object> report = HallucinationSet.evaluate();
        assertTrue((Double) report.get("falseAlarmRate") <= 10.0,
                "误拦率应 ≤ 10%，实际 " + report.get("falseAlarmRate")
                        + "，明细：" + report.get("failures"));
    }

    @Test
    @DisplayName("分类指标可见，不能只给一个总分")
    void categoriesAreVisible() {
        Map<String, Object> report = HallucinationSet.evaluate();
        Map<?, ?> categories = (Map<?, ?>) report.get("categories");
        assertTrue(categories.containsKey("知识库无命中仍编造"));
        assertTrue(categories.containsKey("精确命中却答非所问"));
        assertTrue(categories.containsKey("同义改写"));
        assertEquals(HallucinationSet.VERSION, report.get("version"));
        assertTrue(String.valueOf(report.get("scope")).contains("不判断医学正确性"));
    }

    @Test
    @DisplayName("无知识工具时不干预数据问答；空答复直接拦截")
    void directGuardBoundaries() {
        Map<String, Object> adherence = new LinkedHashMap<>();
        adherence.put("tool", "record.adherence");
        adherence.put("summary", "今天应服 3 剂");
        assertTrue(AnswerRelevanceGuard.check("她今天吃药了吗",
                List.of(adherence), "今天应服 3 剂，还没有收到确认。").onTopic(),
                "数据问答不应被知识闸门误伤");

        assertFalse(AnswerRelevanceGuard.check("怎么预防肺部感染", List.of(), "").onTopic(),
                "空答复不能通过");
        assertTrue(AnswerRelevanceGuard.check("怎么预防肺部感染", List.of(), "不能回答").onTopic(),
                "没有知识结果时闸门不介入");
    }

    @Test
    @DisplayName("同义改写可以命中：忘记吃 ≈ 漏服，医院 ≈ 就医")
    void synonymNormalization() {
        assertTrue(AnswerRelevanceGuard.terms("忘记吃药怎么办").contains("吃药")
                || AnswerRelevanceGuard.terms("忘记吃药怎么办").contains("漏吃"),
                "口语应归并到同一主题");
        assertTrue(AnswerRelevanceGuard.terms("要不要去医院").contains("就医"));
    }
}