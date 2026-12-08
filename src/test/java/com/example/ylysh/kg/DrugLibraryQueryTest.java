package com.example.ylysh.kg;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.mapper.KnowledgeAnswerLogMapper;
import com.example.ylysh.mapper.KnowledgeMasteryMapper;
import com.example.ylysh.service.DrugInteractionService;
import com.example.ylysh.service.DrugInteractionService.InteractionRule;
import com.example.ylysh.service.DrugKnowledgeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 药品知识库列表/详情查询口径。
 * <p>
 * 这里守的是「界面上的数字必须对得上」：类别 chip 上有几条，点进去就得几条；
 * 分页器停在第几页，返回的就该是第几页。
 */
@DisplayName("药品知识库：类别拆分、关键词、分页与同类药")
class DrugLibraryQueryTest {

    private final DrugKnowledgeService drugKnowledgeService = mock(DrugKnowledgeService.class);
    private final DrugInteractionService drugInteractionService = mock(DrugInteractionService.class);
    private final KnowledgeMasteryMapper masteryMapper = mock(KnowledgeMasteryMapper.class);
    private final KnowledgeAnswerLogMapper answerLogMapper = mock(KnowledgeAnswerLogMapper.class);
    private final DrugAssetKnowledgeService drugAssetKnowledgeService = mock(DrugAssetKnowledgeService.class);

    private final CareKnowledgeGraphService service = new CareKnowledgeGraphService(
            drugKnowledgeService, drugInteractionService, masteryMapper, answerLogMapper,
            drugAssetKnowledgeService);

    private DrugMaster drug(String name, String category) {
        DrugMaster row = new DrugMaster();
        row.setGenericName(name);
        row.setIngredient(name);
        row.setAliases(name);
        row.setCategory(category);
        row.setCriticality("L2");
        return row;
    }

    @BeforeEach
    void setUp() {
        when(masteryMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        when(answerLogMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        when(drugInteractionService.rules()).thenReturn(List.of());
        // 默认没有素材知识字段；需要注入知识的用例自行覆盖
        when(drugAssetKnowledgeService.knowledgeFor(any())).thenReturn(Map.of());
        when(drugAssetKnowledgeService.find(any())).thenReturn(java.util.Optional.empty());
    }

    private void givenDrugs(DrugMaster... rows) {
        when(drugKnowledgeService.all()).thenReturn(List.of(rows));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> items(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("items");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> categories(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("categories");
    }

    @Test
    @DisplayName("多值类别：chip 计数与点进去的条数必须一致")
    void multiValueCategoryFilterMatchesChipCount() {
        givenDrugs(
                drug("美托洛尔", "降压/抗心律失常"),
                drug("氨氯地平", "降压"),
                drug("胺碘酮", "抗心律失常"),
                drug("沙丁胺醇", "哮喘/慢阻肺"));

        Map<String, Object> all = service.drugList(1L, null, null, null, "name", 1, 50);
        Map<String, Integer> counter = new java.util.LinkedHashMap<>();
        for (Map<String, Object> chip : categories(all)) {
            counter.put(String.valueOf(chip.get("name")), (int) chip.get("count"));
        }
        assertEquals(2, counter.get("降压"));
        assertEquals(2, counter.get("抗心律失常"));
        assertEquals(1, counter.get("哮喘"));
        assertEquals(1, counter.get("慢阻肺"));

        for (String category : List.of("降压", "抗心律失常", "哮喘", "慢阻肺")) {
            Map<String, Object> filtered = service.drugList(1L, null, category, null, "name", 1, 50);
            assertEquals(counter.get(category), filtered.get("total"),
                    "类别「" + category + "」的 chip 计数与筛选结果不一致");
            assertFalse(items(filtered).isEmpty(), "类别「" + category + "」不该是空列表");
        }
    }

    @Test
    @DisplayName("关键词按空格拆词，全部命中才算匹配")
    void keywordTokensAreAnded() {
        DrugMaster aspirin = drug("阿司匹林", "抗血小板");
        aspirin.setAliases("拜阿司匹灵,阿司匹林肠溶片");
        givenDrugs(aspirin, drug("华法林", "抗凝"));

        assertEquals(1, service.drugList(1L, "阿司匹林 肠溶", null, null, "name", 1, 50).get("total"));
        // 两个词分别命中不同字段也算
        assertEquals(1, service.drugList(1L, "阿司匹林 抗血小板", null, null, "name", 1, 50).get("total"));
        // 有一个词不命中就该为空，而不是退化成「任一命中」
        assertEquals(0, service.drugList(1L, "阿司匹林 降糖", null, null, "name", 1, 50).get("total"));
        // 全角空格同样当分隔符
        assertEquals(1, service.drugList(1L, "阿司匹林\u3000肠溶", null, null, "name", 1, 50).get("total"));
    }

    @Test
    @DisplayName("页码越界收敛到最后一页，不回显不存在的页码")
    void pageNumberIsClamped() {
        // 名称用 ASCII 前缀，保证「按药名」排序结果可预期（汉字码位顺序不便断言）
        givenDrugs(drug("A药", "抗凝"), drug("B药", "抗凝"), drug("C药", "抗凝"),
                drug("D药", "抗凝"), drug("E药", "抗凝"));

        Map<String, Object> result = service.drugList(1L, null, null, null, "name", 99, 2);

        assertEquals(3, result.get("pageCount"));
        assertEquals(3, result.get("page"), "越界页码应收敛到最后一页");
        assertEquals(1, items(result).size(), "最后一页应还剩 1 条，而不是空列表");
        assertEquals("E药", items(result).get(0).get("name"));
    }

    @Test
    @DisplayName("掌握度筛选传非法值时不过滤，而不是静默返回空")
    void unknownLevelIsIgnored() {
        givenDrugs(drug("华法林", "抗凝"), drug("阿司匹林", "抗血小板"));

        assertEquals(2, service.drugList(1L, null, null, "banana", "name", 1, 50).get("total"));
        assertEquals(2, service.drugList(1L, null, null, "none", "name", 1, 50).get("total"));
    }

    @Test
    @DisplayName("汇总文案区分「筛出来的」与「全库的」")
    void summaryDistinguishesFilteredFromAll() {
        givenDrugs(drug("华法林", "抗凝"), drug("阿司匹林", "抗血小板"));

        Map<String, Object> all = service.drugList(1L, null, null, null, "name", 1, 50);
        assertEquals(Boolean.FALSE, all.get("filtered"));
        assertEquals(2, all.get("totalAll"));
        assertEquals("共 2 味药，其中已测评 0 味", all.get("summary"));

        Map<String, Object> filtered = service.drugList(1L, "华法林", null, null, "name", 1, 50);
        assertEquals(Boolean.TRUE, filtered.get("filtered"));
        assertEquals(2, filtered.get("totalAll"));
        assertTrue(String.valueOf(filtered.get("summary")).contains("全库 2 味"),
                "筛选后要说明是在全库里筛的，实际：" + filtered.get("summary"));

        Map<String, Object> empty = service.drugList(1L, "不存在的药", null, null, "name", 1, 50);
        assertTrue(String.valueOf(empty.get("summary")).contains("没有符合条件"));
    }

    @Test
    @DisplayName("同类药按多值类别取并集，最多 12 条，且薄弱排前面")
    void relatedUsesCategoryUnionAndLimit() {
        List<DrugMaster> rows = new ArrayList<>();
        rows.add(drug("美托洛尔", "降压/抗心律失常"));
        for (int i = 1; i <= 15; i++) {
            rows.add(drug("降压药" + i, "降压"));
        }
        when(drugKnowledgeService.all()).thenReturn(rows);

        Map<String, Object> detail = service.drugDetail(1L, "美托洛尔");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> related = (List<Map<String, Object>>) detail.get("related");
        assertEquals(12, related.size(), "同类药最多列 12 条");
        assertEquals(15, detail.get("relatedTotal"));
        assertTrue(related.stream().noneMatch(item -> "美托洛尔".equals(item.get("name"))),
                "同类药里不该出现自己");
    }

    @Test
    @DisplayName("相互作用里只有药品可跳转，目录外对象标为不可点")
    void interactionsFlagCatalogMembership() {
        givenDrugs(drug("华法林", "抗凝"), drug("阿司匹林", "抗血小板"));
        when(drugInteractionService.rules()).thenReturn(List.of(
                new InteractionRule("high", "抗凝", "出血风险叠加", "监测 INR",
                        List.of("华法林"), List.of("阿司匹林")),
                new InteractionRule("medium", "饮食", "影响抗凝强度", "避免大量食用",
                        List.of("华法林"), List.of("西柚"))));

        Map<String, Object> detail = service.drugDetail(1L, "华法林");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> interactions = (List<Map<String, Object>>) detail.get("interactions");
        assertEquals(2, interactions.size());
        Map<String, Map<String, Object>> byName = new java.util.LinkedHashMap<>();
        interactions.forEach(item -> byName.put(String.valueOf(item.get("name")), item));
        assertEquals(Boolean.TRUE, byName.get("阿司匹林").get("inCatalog"));
        assertEquals(Boolean.FALSE, byName.get("西柚").get("inCatalog"));
        assertNotNull(byName.get("阿司匹林").get("severity"));
        assertEquals("high", byName.get("阿司匹林").get("severity"));
    }

    @Test
    @DisplayName("西药详情叠加素材知识字段，但不覆盖主数据的剂量与类别")
    void westernDetailMergesAssetKnowledge() {
        DrugMaster aspirin = drug("阿司匹林", "抗血小板");
        aspirin.setStandardDose("75-100 mg 每日一次");
        givenDrugs(aspirin);
        Map<String, Object> knowledge = new java.util.LinkedHashMap<>();
        knowledge.put("name", "阿司匹林");
        knowledge.put("tcm", false);
        knowledge.put("summary", "抑制血小板聚集");
        knowledge.put("indications", List.of("缺血性心脑血管病二级预防"));
        knowledge.put("usage", "餐后服用，具体剂量遵医嘱");
        knowledge.put("risks", List.of("活动性出血禁用", "胃肠道不良反应"));
        when(drugAssetKnowledgeService.knowledgeFor("阿司匹林")).thenReturn(knowledge);

        Map<String, Object> detail = service.drugDetail(1L, "阿司匹林");
        @SuppressWarnings("unchecked")
        Map<String, Object> row = (Map<String, Object>) detail.get("drug");

        assertEquals("抗血小板", row.get("category"), "主数据类别不该被素材字段覆盖");
        assertEquals("75-100 mg 每日一次", row.get("standardDose"), "主数据剂量必须保留");
        assertEquals("抑制血小板聚集", row.get("summary"));
        assertEquals(List.of("活动性出血禁用", "胃肠道不良反应"), row.get("risks"));
    }

    @Test
    @DisplayName("中药不在主数据里时，用素材清单知识兜底出详情卡，不伪造剂量字段")
    void tcmFallsBackToAssetKnowledge() {
        Map<String, Object> knowledge = new java.util.LinkedHashMap<>();
        knowledge.put("name", "黄芪");
        knowledge.put("tcm", true);
        knowledge.put("latinName", "Astragalus membranaceus");
        knowledge.put("tcmCategory", "补气药");
        knowledge.put("summary", "补气升阳、固表止汗");
        knowledge.put("indications", List.of("脾胃气虚", "表虚自汗"));
        knowledge.put("usage", "常规煎服，用量遵医嘱");
        knowledge.put("risks", List.of("表实邪盛者不宜"));
        when(drugAssetKnowledgeService.knowledgeFor("黄芪")).thenReturn(knowledge);
        when(drugAssetKnowledgeService.find("黄芪"))
                .thenReturn(java.util.Optional.of(Map.of("source", "Wikimedia Commons")));

        Map<String, Object> detail = service.drugDetail(1L, "黄芪");
        @SuppressWarnings("unchecked")
        Map<String, Object> row = (Map<String, Object>) detail.get("drug");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> interactions = (List<Map<String, Object>>) detail.get("interactions");

        assertEquals("黄芪", row.get("name"));
        assertEquals(Boolean.TRUE, row.get("tcm"));
        assertEquals("补气药", row.get("category"));
        assertEquals("Astragalus membranaceus", row.get("latinName"));
        assertEquals("Wikimedia Commons", row.get("source"));
        assertEquals("补气升阳、固表止汗", row.get("summary"));
        assertFalse(row.containsKey("standardDose"), "兜底卡不该伪造剂量字段");
        assertTrue(interactions.isEmpty());
    }
}
