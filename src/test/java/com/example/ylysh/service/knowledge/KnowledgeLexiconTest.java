package com.example.ylysh.service.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 方案 D 词表契约测试：加载容错、权重收敛、实体命中判定。
 * 词表是运营可改的配置，必须保证"一条坏数据不影响其余词条"。
 */
class KnowledgeLexiconTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("正常词表：同义词与实体都能解析，实体别名参与匹配")
    void shouldParseValidLexicon() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {
                  "version": "1.1",
                  "synonyms": {"拉肚子": ["腹泻"], "空词": []},
                  "entities": [
                    {"name": "阿司匹林", "aliases": ["拜阿司匹灵"], "weight": 24},
                    {"name": "卒中", "aliases": ["中风"], "weight": 24}
                  ]
                }
                """));
        assertEquals("1.1", lexicon.version());
        assertEquals(List.of("腹泻"), lexicon.synonyms().get("拉肚子"));
        assertFalse(lexicon.synonyms().containsKey("空词"), "空映射应被丢弃");
        assertEquals(2, lexicon.entities().size());
        assertTrue(lexicon.warnings().stream().anyMatch(item -> item.contains("空词")));
    }

    @Test
    @DisplayName("实体权重越界收敛到上限，非法权重回退默认值，重名保留首条")
    void shouldClampWeightsAndDropDuplicates() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {
                  "entities": [
                    {"name": "阿司匹林", "weight": 999},
                    {"name": "阿司匹林", "weight": 10},
                    {"name": "卒中", "weight": -5},
                    {"aliases": ["无名字"]}
                  ]
                }
                """));
        assertEquals(2, lexicon.entities().size(), "重名与缺名都应被过滤");
        assertEquals(KnowledgeLexicon.MAX_ENTITY_WEIGHT, lexicon.entities().get(0).weight());
        assertEquals(KnowledgeLexicon.DEFAULT_ENTITY_WEIGHT, lexicon.entities().get(1).weight());
        assertFalse(lexicon.warnings().isEmpty());
    }

    @Test
    @DisplayName("实体加权：查询别名 + 标题实体才加分，单边命中不加分")
    void shouldScoreOnlyWhenBothSidesMatch() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {"entities": [{"name": "阿司匹林", "aliases": ["拜阿司匹灵"], "weight": 24}]}
                """));
        assertEquals(24, lexicon.bestBonus("拜阿司匹灵能长期吃吗", "阿司匹林与抗血小板药"));
        assertEquals(24, lexicon.bestBonus("阿司匹林怎么吃", "阿司匹林与抗血小板药"));
        assertEquals(0, lexicon.bestBonus("阿司匹林怎么吃", "药品不良反应怎么发现"));
        assertEquals(0, lexicon.bestBonus("布洛芬怎么吃", "阿司匹林与抗血小板药"));
        assertEquals(0, lexicon.bestBonus("", "阿司匹林与抗血小板药"));
    }

    @Test
    @DisplayName("内置兜底：无外部词表时不产生任何额外加分，行为与升级前一致")
    void shouldFallbackToBuiltin() {
        KnowledgeLexicon lexicon = KnowledgeLexicon.defaults();
        assertTrue(lexicon.entities().isEmpty());
        assertTrue(lexicon.synonyms().isEmpty());
        assertEquals(0, lexicon.bestBonus("阿司匹林怎么吃", "阿司匹林与抗血小板药"));
        assertEquals("builtin", lexicon.version());
    }

    @Test
    @DisplayName("术语标准化：别名命中后扩展同概念其他说法，条目标签可归并出扩展词")
    void shouldExpandConceptsFromQueryAndTags() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {"concepts": [
                  {"term": "压疮", "aliases": ["褥疮", "压力性损伤"], "related": ["翻身", "减压垫"]},
                  {"term": "卒中", "aliases": ["中风", "脑梗"], "related": ["偏瘫"]}
                ]}
                """));
        List<String> queryExpansions = lexicon.queryExpansions("褥疮怎么护理");
        assertTrue(queryExpansions.contains("压疮"), "应归并到标准词：" + queryExpansions);
        assertTrue(queryExpansions.contains("压力性损伤"));
        assertTrue(queryExpansions.contains("翻身"));
        assertFalse(queryExpansions.contains("褥疮"), "原话里的词不应重复扩展");

        List<String> expanded = lexicon.expandedKeywords(List.of("褥疮", "翻身"));
        assertTrue(expanded.contains("压疮"));
        assertTrue(expanded.contains("减压垫"));

        assertTrue(lexicon.keywordUniverse().contains("中风"), "语音关键词全集应包含口语别名");
        assertTrue(lexicon.keywordUniverse().contains("脑梗"));
        assertTrue(lexicon.keywordUniverse().contains("翻身"));
    }

    @Test
    @DisplayName("术语表容错：缺 term 或 term 重复时跳过并告警")
    void shouldTolerateInvalidConcept() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {"concepts": [
                  {"term": "压疮", "aliases": ["褥疮"]},
                  {"term": "压疮", "aliases": ["重复"]},
                  {"aliases": ["无标准词"]}
                ]}
                """));
        assertEquals(1, lexicon.concepts().size());
        assertTrue(lexicon.warnings().stream().anyMatch(item -> item.contains("重复")));
    }

    @Test
    @DisplayName("实体扩展字段：分类、场景、临床属性、关联关系都应解析")
    void shouldParseEntityMetadata() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {"entities": [
                  {"name": "胃管", "aliases": ["鼻胃管"], "category": "管路", "scenario": "肠内营养",
                   "attributes": {"固定方式": "双重固定"}, "related": ["鼻饲"]},
                  {"name": "鼻饲", "weight": 22}
                ]}
                """));
        KnowledgeLexicon.EntityRule rule = lexicon.entities().get(0);
        assertEquals("管路", rule.category());
        assertEquals("肠内营养", rule.scenario());
        assertEquals("双重固定", rule.attributes().get("固定方式"));
        assertEquals(List.of("鼻饲"), rule.related());
        assertTrue(lexicon.warnings().isEmpty(), "关联目标都已定义，不应告警：" + lexicon.warnings());
    }

    @Test
    @DisplayName("关联关系悬空时应告警，避免实体链接指向不存在的节点")
    void shouldWarnDanglingRelation() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {"entities": [{"name": "胃管", "related": ["不存在的实体"]}]}
                """));
        assertTrue(lexicon.warnings().stream().anyMatch(item -> item.contains("未在词表中定义")),
                "应提示悬空关联：" + lexicon.warnings());
    }

    @Test
    @DisplayName("属性加权：实体命中标题 + 提问命中属性关键词才加分，且不超过上限")
    void shouldScoreAttributeBonusWithinCap() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {"singleCharPolicy": {"maxWeight": 6, "allow": ["堵", "换"]},
                 "attributeWeights": {"固定": 6, "堵": 6, "换": 3, "无效": 0},
                 "entities": [{"name": "尿管", "aliases": ["导尿管"],
                               "attributes": {"固定方式": "大腿内侧固定", "常见问题": "堵管、脱出"}}]}
                """));
        assertEquals(6, lexicon.attributeBonus("尿管怎么固定", "尿管与尿袋护理"));
        assertEquals(6, lexicon.attributeBonus("导尿管堵了怎么办", "尿管与尿袋护理"));
        assertEquals(12, lexicon.attributeBonus("尿管堵了怎么固定", "尿管与尿袋护理"),
                "多项命中累加后应等于 12");
        assertEquals(0, lexicon.attributeBonus("尿管怎么固定", "术后引流管护理"), "实体不匹配标题不加分");
        assertEquals(0, lexicon.attributeBonus("今天天气不错", "尿管与尿袋护理"), "无属性词不加分");
        assertFalse(lexicon.attributeWeights().containsKey("无效"));
    }

    @Test
    @DisplayName("单字属性词复核：未评审白名单的收敛为 3 分并告警，已评审的保留原权重")
    void shouldClampUnreviewedSingleCharWeight() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {"singleCharPolicy": {"maxWeight": 6, "allow": ["堵"]},
                 "attributeWeights": {"堵": 6, "漏": 5, "换": 3, "固定": 6}}
                """));
        assertEquals(6, lexicon.attributeWeights().get("堵"), "白名单内且不超上限，应保留 6");
        assertEquals(3, lexicon.attributeWeights().get("漏"), "未评审单字应收敛为 3");
        assertEquals(3, lexicon.attributeWeights().get("换"), "未评审单字应收敛为 3");
        assertEquals(6, lexicon.attributeWeights().get("固定"), "多字属性词不受单字策略影响");
        assertTrue(lexicon.warnings().stream().anyMatch(item -> item.contains("未在复核白名单")),
                "应收敛并提示复核：" + lexicon.warnings());
    }

    @Test
    @DisplayName("器械意图判定：点名管路器械且标题匹配时为真，普通问法为假")
    void shouldDetectTubeIntent() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {"entities": [
                  {"name": "尿管", "aliases": ["导尿管"], "category": "管路"},
                  {"name": "阿司匹林", "aliases": ["拜阿司匹灵"], "category": "药品"}
                ]}
                """));
        assertTrue(lexicon.isTubeIntent("拔了尿管尿不出来", "尿管与尿袋护理"));
        assertTrue(lexicon.isTubeIntent("导尿管怎么固定", "尿管与尿袋护理"));
        assertFalse(lexicon.isTubeIntent("阿司匹林怎么吃", "阿司匹林与抗血小板药"),
                "药品实体不参与器械优先");
        assertFalse(lexicon.isTubeIntent("今天天气不错", "尿管与尿袋护理"));
    }

    @Test
    @DisplayName("词表巡检：能找出未出现在知识库里的实体")
    void shouldReportEntitiesAbsentFromCorpus() throws Exception {
        KnowledgeLexicon lexicon = KnowledgeLexicon.parse(MAPPER.readTree("""
                {"entities": [
                  {"name": "阿司匹林"},
                  {"name": "不存在的药"}
                ]}
                """));
        List<String> missing = lexicon.entitiesAbsentFrom("阿司匹林与抗血小板药的注意事项");
        assertEquals(List.of("不存在的药"), missing);
    }
}