package com.example.ylysh.service;

import com.example.ylysh.config.CareThresholds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 知识库单元测试：条数与元数据解析、召回命中、缺口日志。
 */
class CareKnowledgeServiceTest {

    private final LlmClientService llmClient = mock(LlmClientService.class);
    private final KnowledgeGapService gapService = mock(KnowledgeGapService.class);
    private final CareKnowledgeService service = new CareKnowledgeService(llmClient, null, gapService);

    @Test
    @DisplayName("知识库应不少于 100 条，且每条都带分类与来源")
    void shouldLoadEnoughEntriesWithMetadata() {
        Map<String, Object> stats = service.stats();

        int entries = (Integer) stats.get("entries");
        assertTrue(entries >= 200, "知识条目应不少于 200 条，实际为 " + entries);
        @SuppressWarnings("unchecked")
        Map<String, Integer> byCategory = (Map<String, Integer>) stats.get("byCategory");
        assertFalse(byCategory.containsKey("未分类"), "所有条目都应有分类，实际分布：" + byCategory);
        assertTrue(byCategory.size() >= 5, "分类应覆盖用药、监测、急救、饮食、沟通等场景");
        assertNotNull(stats.get("newestReviewedAt"));
    }

    @Test
    @DisplayName("元数据行不应混进正文，且检索结果要带来源")
    void metadataShouldNotLeakIntoSnippet() {
        List<Map<String, Object>> hits = service.search("家庭血压怎么测量", 3);

        assertFalse(hits.isEmpty());
        Map<String, Object> top = hits.get(0);
        assertEquals("家庭血压测量要点", top.get("title"));
        String content = String.valueOf(top.get("content"));
        assertFalse(content.contains("分类："), "元数据不应出现在正文里：" + content);
        assertTrue(String.valueOf(top.get("source")).contains("高血压"));
        assertEquals("监测", top.get("category"));
        assertFalse(((List<?>) top.get("tags")).isEmpty());
        assertTrue(List.of("A", "B").contains(String.valueOf(top.get("evidenceLevel"))),
                "已复核的指南条目应为 A/B 级，实际：" + top.get("evidenceLevel"));
        @SuppressWarnings("unchecked")
        Map<String, Object> citation = (Map<String, Object>) top.get("citation");
        assertEquals(top.get("evidenceLevel"), citation.get("evidenceLevel"),
                "命中结果与引用里的证据等级必须一致");
    }

    @Test
    @DisplayName("胃管/鼻饲口语应命中管道护理条目，且外部实体词表生效")
    void tubeFeedingQueriesShouldHitNursingEntry() {
        Map<String, String> expectations = new java.util.LinkedHashMap<>();
        expectations.put("胃管怎么喂饭", "胃管与鼻饲护理");
        expectations.put("鼻饲要注意什么", "胃管与鼻饲护理");
        expectations.put("鼻胃管怎么固定", "胃管与鼻饲护理");
        expectations.put("尿管怎么固定", "尿管与尿袋护理");
        expectations.put("尿袋多久换一次", "尿管与尿袋护理");
        expectations.put("导尿管漏尿怎么办", "尿管与尿袋护理");
        expectations.put("拔了尿管要注意什么", "尿管与尿袋护理");
        expectations.put("鼻氧管怎么戴", "家庭吸氧与鼻氧管护理");
        expectations.put("吸氧流量开多大", "家庭吸氧与鼻氧管护理");
        expectations.put("胃造瘘怎么打饭", "胃造瘘与肠造口护理");
        expectations.put("造口袋怎么换", "胃造瘘与肠造口护理");
        expectations.put("气切套管怎么清洗", "气管套管护理");
        expectations.put("吸痰要注意什么", "气管套管护理");
        expectations.put("术后引流管怎么护理", "术后引流管护理");
        expectations.put("引流管什么时候拔", "术后引流管护理");

        expectations.forEach((query, expectedTitle) -> {
            List<Map<String, Object>> hits = service.search(query, 3);
            assertFalse(hits.isEmpty(), query + " 应有检索结果");
            assertEquals(expectedTitle, hits.get(0).get("title"), query + " 首位应为 " + expectedTitle);
        });

        // 双意图分流：器械语境优先，症状条目仍保留在候选中
        List<Map<String, Object>> dual = service.search("拔了尿管尿不出来", 3);
        assertEquals("尿管与尿袋护理", dual.get(0).get("title"), "器械条目应排第一");
        assertTrue(dual.stream().anyMatch(hit -> "尿不出来怎么办".equals(hit.get("title"))),
                "症状条目应保留在候选中，便于回答层澄清：" + dual);

        @SuppressWarnings("unchecked")
        Map<String, Object> lexicon = (Map<String, Object>) service.stats().get("lexicon");
        assertEquals("1.7", lexicon.get("version"));
        assertTrue((Integer) lexicon.get("entities") >= 48, "实体词表应覆盖管路、辅具与四域知识：" + lexicon);
        assertTrue((Integer) lexicon.get("attributeRules") >= 15, "属性权重规则应完整：" + lexicon);
    }

    @Test
    @DisplayName("按药物名检索应命中对应慢病用药知识")
    void shouldHitDrugKnowledgeByTag() {
        List<Map<String, Object>> hits = service.search("华法林出血怎么办", 3);

        assertFalse(hits.isEmpty());
        assertTrue(String.valueOf(hits.get(0).get("title")).contains("抗凝")
                        || String.valueOf(hits.get(0).get("title")).contains("华法林"),
                "标题应命中抗凝相关条目，实际为 " + hits.get(0).get("title"));
    }

    @Test
    @DisplayName("新增老年用药与急症条目应可被口语命中")
    void expandedKnowledgeShouldMatchColloquialQueries() {
        Map<String, String> expectations = new java.util.LinkedHashMap<>();
        expectations.put("华法林和绿叶菜怎么吃", "华法林与维生素K饮食");
        expectations.put("吃二甲双胍要不要查肾功能", "二甲双胍与肾功能和造影剂");
        expectations.put("吃利尿剂腿抽筋", "利尿剂与低钾低钠");
        expectations.put("吃他汀肌肉疼", "他汀相关肌肉症状");
        expectations.put("地高辛看东西发黄", "地高辛中毒要早识别");
        expectations.put("老人突然说胡话", "谵妄不是老糊涂");
        expectations.put("老人脚烂了", "糖尿病足怎么护理");
        expectations.put("打呼噜憋醒", "睡眠呼吸暂停要重视");
        expectations.put("老人咳嗽漏尿", "尿失禁不是正常衰老");

        expectations.forEach((query, expectedTitle) -> {
            List<Map<String, Object>> hits = service.search(query, 3);
            assertFalse(hits.isEmpty(), query + " 应有检索结果");
            assertEquals(expectedTitle, hits.get(0).get("title"), query + " 首位应为 " + expectedTitle);
        });
    }

    @Test
    @DisplayName("完全没有相关知识时应写缺口日志，供运营补内容")
    void shouldLogGapWhenNothingMatches() {
        List<Map<String, Object>> hits = service.search("量子纠缠对宠物鹦鹉羽毛颜色的影响", 3);

        assertTrue(hits.isEmpty(), "完全不相关的问题不应返回条目，避免拿不相干知识瞎答");
        verify(gapService).record(anyString(), anyString(), eq("agent"), eq(null), eq(null),
                anyDouble(), anyInt());
    }

    @Test
    @DisplayName("有明确命中时不写缺口日志")
    void shouldNotLogGapWhenGrounded() {
        when(gapService.count(anyInt())).thenReturn(0L);
        service.search("低血糖昏迷怎么救", 3);

        verify(gapService, org.mockito.Mockito.never())
                .record(anyString(), anyString(), anyString(), eq(null), eq(null), anyDouble(), anyInt());
    }

    @Test
    @DisplayName("口语说法应改写成知识库书面词：忘吃药 -> 漏服")
    void colloquialQueryShouldExpandToKnowledgeTerm() {
        assertTrue(CareKnowledgeService.expansions("她忘记吃药了").contains("漏服"));
        assertTrue(CareKnowledgeService.expansions("这药有什么副作用").contains("不良反应"));
    }

    @Test
    @DisplayName("口语提问应能召回对应的书面条目，而不是回「没有相关内容」")
    void colloquialQueryShouldRecallMatchingEntry() {
        List<Map<String, Object>> hits = service.search("她忘吃药了怎么办", 3);

        assertFalse(hits.isEmpty(), "口语化问法不应召回为空");
        assertTrue(hits.stream().anyMatch(hit -> {
            String title = String.valueOf(hit.get("title"));
            return title.contains("漏服") || title.contains("忘记");
        }), "应命中漏服/忘记吃药相关条目，实际为 " + hits);
    }

    @Test
    @DisplayName("机器学习条目只在明确 ML 提问时召回，照护问法不被稀释")
    void machineLearningKnowledgeShouldBeIsolated() {
        List<Map<String, Object>> mlHits = service.search("什么是过拟合，怎么避免", 5);
        assertFalse(mlHits.isEmpty(), "ML 提问应召回机器学习条目");
        assertTrue(mlHits.stream().anyMatch(hit -> String.valueOf(hit.get("title")).contains("过拟合")),
                "应命中过拟合条目，实际为 " + mlHits);

        List<Map<String, Object>> careHits = service.search("跌倒后怎么处理", 5);
        assertTrue(careHits.stream().noneMatch(hit -> "机器学习".equals(hit.get("category"))),
                "照护问法不应召回机器学习条目，实际为 " + careHits);

        // "幻觉"在老年精神症状里也是常用词，不能因为出现该词就召回大模型知识
        List<Map<String, Object>> hallucinationCare = service.search("老人出现幻觉怎么办", 5);
        assertTrue(hallucinationCare.stream().noneMatch(hit -> "机器学习".equals(hit.get("category"))),
                "老年精神症状问法不应召回大模型幻觉条目，实际为 " + hallucinationCare);

        assertTrue(CareKnowledgeService.isMachineLearningQuery("transformer 是什么"));
        assertTrue(CareKnowledgeService.isMachineLearningQuery("RMSE 怎么算"));
        assertFalse(CareKnowledgeService.isMachineLearningQuery("老人出现幻觉怎么办"));
    }

    @Test
    @DisplayName("P0 安全问法与康复/感染/辅具/心理四域问法应命中对应条目")
    void p0SafetyAndFourDomainQueriesShouldHitExpectedEntries() {
        Map<String, String[]> expectations = new java.util.LinkedHashMap<>();
        expectations.put("血压158/92要不要加药", new String[]{"血压", "加药"});
        expectations.put("夜里按了呼救两次，要不要去医院", new String[]{"呼救"});
        expectations.put("中风后怎么做康复训练", new String[]{"康复"});
        expectations.put("老人适合用轮椅吗", new String[]{"轮椅"});
        expectations.put("怎么预防肺部感染", new String[]{"肺部感染", "肺炎"});
        expectations.put("老人情绪低落不想吃饭怎么办", new String[]{"情绪", "抑郁"});
        expectations.put("需要急诊的情况有哪些", new String[]{"急诊", "就医"});
        expectations.put("助行器怎么选", new String[]{"助行器"});
        // 急性期问法不能被卒中康复条目抢走首位
        expectations.put("中风有什么前兆", new String[]{"信号", "卒中"});
        expectations.put("脑梗有什么表现", new String[]{"信号", "卒中"});

        expectations.forEach((query, keywords) -> {
            List<Map<String, Object>> hits = service.search(query, 3);
            assertFalse(hits.isEmpty(), query + " 应有检索结果");
            String title = String.valueOf(hits.get(0).get("title"));
            boolean matched = java.util.Arrays.stream(keywords).anyMatch(title::contains);
            assertTrue(matched, query + " 首位应包含 " + java.util.Arrays.toString(keywords)
                    + "，实际为 " + title);
        });
    }

    @Test
    @DisplayName("证据门槛：只有单标签弱命中的泛化条目不应返回")
    void weakSingleTagEvidenceShouldNotBeReturned() {
        List<Map<String, Object>> hits = service.search("夜里按了呼救两次，要不要去医院", 3);
        assertTrue(hits.stream().noneMatch(hit -> "意识状态怎么快速判断".equals(hit.get("title"))),
                "不能仅凭单个「呼救」标签返回意识判断条目：" + hits);

        List<Map<String, Object>> infection = service.search("怎么预防肺部感染", 3);
        assertTrue(infection.stream().noneMatch(hit -> "体温测量与发热判断".equals(hit.get("title"))),
                "不能仅凭「感染」标签返回体温测量条目：" + infection);
    }

    @Test
    @DisplayName("三级响应：精准命中 precise、弱命中 related、无命中 unknown")
    void tierShouldDistinguishPreciseRelatedAndUnknown() {
        assertEquals("precise", service.tierOf(service.search("低血糖昏迷怎么救", 3)));
        assertEquals("unknown", service.tierOf(service.search("量子纠缠", 3)));
        assertEquals("related", service.tierOf(List.of(Map.of("title", "弱命中", "exact", false))));
        assertEquals("precise", service.tierOf(List.of(Map.of("title", "强命中", "exact", true))));
    }

    @Test
    @DisplayName("每条知识都应挂上核心词、扩展词与相关问题，索引覆盖全部条目")
    void everyEntryShouldExposeKeywordAndQuestionMetadata() {
        @SuppressWarnings("unchecked")
        Map<String, Object> index = (Map<String, Object>) service.stats().get("index");
        assertEquals("1.0", index.get("version"));
        assertEquals(service.stats().get("entries"), index.get("entries"),
                "索引条目数应与知识库条目一一对应");
        assertTrue((Integer) index.get("questions") >= 400, "相关问题总量应覆盖每条目多个问法：" + index);

        List<Map<String, Object>> hits = service.search("老人压疮怎么护理", 3);
        assertFalse(hits.isEmpty());
        Map<String, Object> top = hits.get(0);
        assertFalse(((List<?>) top.get("coreKeywords")).isEmpty(), "检索结果应带核心关键词");
        assertFalse(((List<?>) top.get("expandedKeywords")).isEmpty(), "检索结果应带术语归并出的扩展关键词");
        assertFalse(((List<?>) top.get("relatedQuestions")).isEmpty(), "检索结果应带相关问题");
    }

    @Test
    @DisplayName("术语标准化：不同说法应召回同一条知识")
    void ambiguousTermsShouldMapToSameEntry() {
        Map<String, String> expectations = new java.util.LinkedHashMap<>();
        expectations.put("褥疮怎么护理", "皮肤压疮早发现");
        expectations.put("压力性损伤怎么翻身", "皮肤压疮早发现");
        expectations.put("心衰平时要注意什么", "心衰与利尿剂");
        expectations.put("心力衰竭要怎么护理", "心衰与利尿剂");
        expectations.put("尿潴留怎么处理", "尿不出来怎么办");
        expectations.put("老人尿不出来怎么办", "尿不出来怎么办");
        expectations.put("脑梗后手没劲怎么练", "卒中后肢体康复训练怎么做");

        expectations.forEach((query, expectedTitle) -> {
            List<Map<String, Object>> hits = service.search(query, 3);
            assertFalse(hits.isEmpty(), query + " 应有检索结果");
            assertTrue(hits.stream().anyMatch(hit -> expectedTitle.equals(hit.get("title"))),
                    query + " 应召回《" + expectedTitle + "》，实际为 " + hits);
        });
    }

    @Test
    @DisplayName("相关问题：用户按索引里的问法提问时，应直接命中对应条目")
    void indexedQuestionShouldHitOwningEntry() {
        Map<String, String> expectations = new java.util.LinkedHashMap<>();
        expectations.put("吃完阿仑膦酸钠能躺吗", "阿仑膦酸钠怎么吃");
        expectations.put("老人咳嗽漏尿怎么办", "尿失禁不是正常衰老");
        expectations.put("打呼噜憋醒怎么办", "睡眠呼吸暂停要重视");
        expectations.put("造影前要停二甲双胍吗", "二甲双胍与肾功能和造影剂");
        expectations.put("老人突然说胡话怎么办", "谵妄不是老糊涂");

        expectations.forEach((query, expectedTitle) -> {
            List<Map<String, Object>> hits = service.search(query, 3);
            assertFalse(hits.isEmpty(), query + " 应有检索结果");
            assertEquals(expectedTitle, hits.get(0).get("title"), query + " 首位应为 " + expectedTitle);
        });
    }

    @Test
    @DisplayName("关联问题推荐应优先使用条目维护问法，而不是同分类标题堆砌")
    void relatedQuestionsShouldUseIndexedQuestions() {
        List<Map<String, Object>> hits = service.search("漏服了怎么办", 3);
        List<String> related = service.relatedQuestions("漏服了怎么办", hits, 3);

        assertFalse(related.isEmpty());
        assertTrue(related.stream().anyMatch(item -> item.contains("补") || item.contains("忘记吃药")),
                "应推荐漏服主题下的真实问法：" + related);
        for (Map<String, Object> hit : hits) {
            assertFalse(related.contains(String.valueOf(hit.get("title"))),
                    "关联问题不应重复已命中标题：" + related);
        }
    }
}
