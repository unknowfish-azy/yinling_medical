package com.example.ylysh.kg;

import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.service.DrugInteractionService.InteractionRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("用药知识测评：同一键出同一题、答案必在选项里、无数据不出题")
class KnowledgeQuizBuilderTest {

    private DrugMaster drug(String name, String category, String meal, String criticality,
                            String renalNote, String elderlyNote) {
        DrugMaster row = new DrugMaster();
        row.setGenericName(name);
        row.setIngredient(name);
        row.setAliases(name);
        row.setCategory(category);
        row.setMealAdvice(meal);
        row.setCriticality(criticality);
        row.setRenalNote(renalNote);
        row.setElderlyNote(elderlyNote);
        return row;
    }

    private List<DrugMaster> drugs() {
        return List.of(
                drug("阿司匹林", "抗血小板", "餐后", "L1", "eGFR<30 需减量", "高龄慎用，注意消化道出血"),
                drug("华法林", "抗凝", "不限", "L1", null, "高龄慎用，监测 INR"),
                drug("二甲双胍", "降糖", "餐中或餐后", "L1", "eGFR<45 减量", null),
                drug("氨氯地平", "降压", "不限", "L2", null, null),
                drug("辛伐他汀", "调脂", "晚餐后", "L2", null, null));
    }

    private List<InteractionRule> rules() {
        return List.of(new InteractionRule("high", "出血风险",
                "两者均影响凝血功能，出血风险显著升高。", "监测 INR 与大便颜色。",
                List.of("阿司匹林"), List.of("华法林")));
    }

    @Test
    @DisplayName("题目数量受 size 控制，四个维度都会出现")
    void coversDimensions() {
        List<KnowledgeQuizBuilder.Question> questions =
                KnowledgeQuizBuilder.build(drugs(), rules(), 8);
        assertEquals(8, questions.size());
        long distinct = questions.stream()
                .map(KnowledgeQuizBuilder.Question::dimension).distinct().count();
        assertEquals(4, distinct);
    }

    @Test
    @DisplayName("同一题目键两次生成完全一致：题干、选项、答案")
    void deterministic() {
        List<KnowledgeQuizBuilder.Question> first = KnowledgeQuizBuilder.build(drugs(), rules(), 8);
        List<KnowledgeQuizBuilder.Question> second = KnowledgeQuizBuilder.build(drugs(), rules(), 8);
        for (int i = 0; i < first.size(); i++) {
            assertEquals(first.get(i).key(), second.get(i).key());
            assertEquals(first.get(i).options(), second.get(i).options());
            assertEquals(first.get(i).answer(), second.get(i).answer());
        }
    }

    @Test
    @DisplayName("标准答案一定在选项里，且选项不重复")
    void answerInOptions() {
        for (KnowledgeQuizBuilder.Question question : KnowledgeQuizBuilder.build(drugs(), rules(), 12)) {
            assertTrue(question.options().contains(question.answer()),
                    question.key() + " 的答案不在选项里");
            assertEquals(question.options().size(), question.options().stream().distinct().count());
        }
    }

    @Test
    @DisplayName("byKey 能按题目键重算出同一道题，用于判分")
    void byKeyRegenerates() {
        KnowledgeQuizBuilder.Question origin = KnowledgeQuizBuilder.build(drugs(), rules(), 8).get(0);
        Optional<KnowledgeQuizBuilder.Question> rebuilt =
                KnowledgeQuizBuilder.byKey(origin.key(), drugs(), rules());
        assertTrue(rebuilt.isPresent());
        assertEquals(origin.answer(), rebuilt.get().answer());
        assertEquals(origin.options(), rebuilt.get().options());
    }

    @Test
    @DisplayName("非法题目键返回空，不抛异常")
    void invalidKey() {
        assertTrue(KnowledgeQuizBuilder.byKey(null, drugs(), rules()).isEmpty());
        assertTrue(KnowledgeQuizBuilder.byKey("TIMING", drugs(), rules()).isEmpty());
        assertTrue(KnowledgeQuizBuilder.byKey("UNKNOWN:阿司匹林", drugs(), rules()).isEmpty());
        assertTrue(KnowledgeQuizBuilder.byKey("TIMING:不存在的药", drugs(), rules()).isEmpty());
    }

    @Test
    @DisplayName("相互作用题只出真的有规则的药，答案是对侧的药")
    void interactionQuestion() {
        List<KnowledgeQuizBuilder.Question> questions = KnowledgeQuizBuilder.build(drugs(), rules(), 20);
        List<KnowledgeQuizBuilder.Question> interactions = questions.stream()
                .filter(q -> q.dimension() == KnowledgeDimension.INTERACTION).toList();
        assertFalse(interactions.isEmpty());
        for (KnowledgeQuizBuilder.Question question : interactions) {
            assertTrue(List.of("阿司匹林", "华法林").contains(question.drug()));
            assertTrue(List.of("阿司匹林", "华法林").contains(question.answer()));
            assertFalse(question.drug().equals(question.answer()));
        }
    }

    @Test
    @DisplayName("缺给药时机的药不出时机题，而不是编一个")
    void noTimingWhenMissing() {
        DrugMaster blank = new DrugMaster();
        blank.setGenericName("无说明药");
        blank.setAliases("无说明药");
        List<KnowledgeQuizBuilder.Question> questions =
                KnowledgeQuizBuilder.build(List.of(blank), List.of(), 8);
        assertTrue(questions.stream().noneMatch(q -> q.dimension() == KnowledgeDimension.TIMING));
    }

    @Test
    @DisplayName("有肾注意时特殊人群题答案为肾功能不全者，解释用原始提示")
    void specialQuestionUsesRealNote() {
        List<KnowledgeQuizBuilder.Question> questions = KnowledgeQuizBuilder.build(drugs(), rules(), 20);
        KnowledgeQuizBuilder.Question special = questions.stream()
                .filter(q -> q.dimension() == KnowledgeDimension.SPECIAL
                        && q.drug().equals("二甲双胍"))
                .findFirst().orElse(null);
        assertTrue(special != null && special.answer().equals("肾功能不全者"));
        assertEquals("eGFR<45 减量", special.explain());
    }

    @Test
    @DisplayName("判分复用预计算结果：byKey(Context) 与全量重算一致")
    void byKeyWithContext() {
        KnowledgeQuizBuilder.Question origin = KnowledgeQuizBuilder.build(drugs(), rules(), 8).get(0);
        KnowledgeQuizBuilder.Context ctx = KnowledgeQuizBuilder.prepare(drugs(), rules());
        Optional<KnowledgeQuizBuilder.Question> rebuilt = KnowledgeQuizBuilder.byKey(origin.key(), ctx);
        assertTrue(rebuilt.isPresent());
        assertEquals(origin.options(), rebuilt.get().options());
        assertEquals(origin.answer(), rebuilt.get().answer());
    }

    @Test
    @DisplayName("轮转起点不同则换一组题，但每道题的答案仍可按键重算")
    void rotationChangesQuestionSet() {
        List<KnowledgeQuizBuilder.Question> first = KnowledgeQuizBuilder.build(drugs(), rules(), 8, 0);
        List<KnowledgeQuizBuilder.Question> second = KnowledgeQuizBuilder.build(drugs(), rules(), 8, 2);
        List<String> firstKeys = first.stream().map(KnowledgeQuizBuilder.Question::key).collect(Collectors.toList());
        List<String> secondKeys = second.stream().map(KnowledgeQuizBuilder.Question::key).collect(Collectors.toList());
        assertFalse(firstKeys.equals(secondKeys), "换一组应当换题目");
        KnowledgeQuizBuilder.Context ctx = KnowledgeQuizBuilder.prepare(drugs(), rules());
        for (KnowledgeQuizBuilder.Question question : second) {
            Optional<KnowledgeQuizBuilder.Question> rebuilt = KnowledgeQuizBuilder.byKey(question.key(), ctx);
            assertTrue(rebuilt.isPresent());
            assertEquals(question.answer(), rebuilt.get().answer());
        }
    }

    @Test
    @DisplayName("同一轮不出现重复题目")
    void noDuplicateWithinRound() {
        List<KnowledgeQuizBuilder.Question> questions =
                KnowledgeQuizBuilder.build(drugs(), rules(), 12);
        long distinct = questions.stream().map(KnowledgeQuizBuilder.Question::key).distinct().count();
        assertEquals(questions.size(), distinct, "同一轮出了重复题目");
    }

    @Test
    @DisplayName("指定维度后只出该维度的题")
    void buildsSingleDimension() {
        List<KnowledgeQuizBuilder.Question> questions = KnowledgeQuizBuilder.build(
                drugs(), rules(), 8, 0, KnowledgeDimension.SPECIAL);
        assertFalse(questions.isEmpty());
        assertTrue(questions.stream().allMatch(q -> q.dimension() == KnowledgeDimension.SPECIAL));
    }

    @Test
    @DisplayName("题目够用时换一组不重复上一轮")
    void excludePreviousRound() {
        List<KnowledgeQuizBuilder.Question> first =
                KnowledgeQuizBuilder.build(drugs(), rules(), 6, 0);
        List<String> firstKeys = first.stream()
                .map(KnowledgeQuizBuilder.Question::key).collect(Collectors.toList());
        List<KnowledgeQuizBuilder.Question> second = KnowledgeQuizBuilder.build(
                drugs(), rules(), 6, 1, null, new java.util.HashSet<>(firstKeys));
        assertEquals(6, second.size());
        assertTrue(second.stream().noneMatch(q -> firstKeys.contains(q.key())),
                "剩余题目够用时不应重复上一轮的题");
    }

    @Test
    @DisplayName("大药品库 + 多规则时仍应在 3 秒内出完一轮（防止归一化匹配退化）")
    void largeCatalogStaysFast() {
        List<DrugMaster> many = new ArrayList<>();
        List<InteractionRule> rules = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            String name = "测评药" + String.format("%03d", i);
            many.add(drug(name, "类别" + (i % 6), "餐后", "L2",
                    i % 3 == 0 ? "eGFR<45 减量" : null, null));
        }
        for (int i = 0; i < 40; i++) {
            String a = "测评药" + String.format("%03d", i);
            String b = "测评药" + String.format("%03d", (i * 7 + 13) % 80);
            rules.add(new InteractionRule("high", "出血风险" + i, "风险描述", "处置建议",
                    List.of(a), List.of(b)));
        }
        long start = System.currentTimeMillis();
        List<KnowledgeQuizBuilder.Question> questions = KnowledgeQuizBuilder.build(many, rules, 8);
        long cost = System.currentTimeMillis() - start;
        assertEquals(8, questions.size());
        assertTrue(cost < 3000, "出题耗时 " + cost + "ms，超过 3 秒，疑似归一化匹配再次退化");
    }
}
