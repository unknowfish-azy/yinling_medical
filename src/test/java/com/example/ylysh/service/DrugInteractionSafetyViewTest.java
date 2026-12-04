package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 在服药物安全视图：清单排序、冲突合并、错开建议。
 * <p>
 * 只测「视图怎么拼」与「建议怎么算」，相互作用规则本身由 {@link DrugInteractionService} 维护，
 * 不在这里复制一份断言，免得改规则时两处对不上。
 */
class DrugInteractionSafetyViewTest {

    private final MedicationPlanService planService = mock(MedicationPlanService.class);
    private final DrugKnowledgeService knowledgeService = mock(DrugKnowledgeService.class);
    private final DrugInteractionService service =
            new DrugInteractionService(planService, knowledgeService);

    {
        // 主数据读取入口按通用名原样返回，避免测试依赖数据库覆盖层
        when(knowledgeService.criticalityOf(anyString())).thenReturn("L2");
        when(knowledgeService.mealAdviceOf(anyString())).thenReturn("");
        when(knowledgeService.ingredientOf(anyString())).thenAnswer(call -> call.getArgument(0));
    }

    private MedicationPlan plan(long id, String name, String remindTime) {
        MedicationPlan plan = new MedicationPlan();
        plan.setId(id);
        plan.setElderId(7L);
        plan.setMedicineName(name);
        plan.setDosage("1 片");
        plan.setRemindTime(LocalTime.parse(remindTime));
        plan.setStatus(1);
        return plan;
    }

    @Test
    void ordersActivePlansByRemindTimeAndCountsDistinctIngredients() {
        when(planService.listByElderId(7L)).thenReturn(List.of(
                plan(2L, "碳酸钙", "20:00"),
                plan(1L, "阿仑膦酸钠", "08:00")));

        Map<String, Object> view = service.safetyView(7L);
        List<?> active = (List<?>) view.get("activePlans");

        assertThat(active).hasSize(2);
        assertThat(((Map<?, ?>) active.get(0)).get("medicineName")).isEqualTo("阿仑膦酸钠");
        assertThat(((Map<?, ?>) active.get(1)).get("medicineName")).isEqualTo("碳酸钙");
        assertThat(stats(view).get("drugCount")).isEqualTo(2);
    }

    @Test
    void suggestsShiftWhenRuleRequiresGap() {
        // 阿仑膦酸钠与碳酸钙的规则写明「错开至少 2 小时」
        when(planService.listByElderId(7L)).thenReturn(List.of(
                plan(1L, "阿仑膦酸钠", "08:00"),
                plan(2L, "碳酸钙", "09:00")));

        Map<String, Object> view = service.safetyView(7L);
        List<?> conflicts = (List<?>) view.get("conflicts");

        assertThat(conflicts).hasSize(1);
        Map<?, ?> conflict = (Map<?, ?>) conflicts.get(0);
        assertThat(conflict.get("category")).isEqualTo("吸收下降");
        assertThat(conflict.get("gapHours")).isEqualTo(2);
        assertThat(conflict.get("shiftSuggestion").toString())
                .contains("碳酸钙").contains("10:00 之后");
    }

    @Test
    void flagsDuplicateIngredientAsHighRisk() {
        when(planService.listByElderId(7L)).thenReturn(List.of(
                plan(1L, "阿司匹林", "08:00"),
                plan(2L, "拜阿司匹灵", "09:00")));

        Map<String, Object> view = service.safetyView(7L);
        List<?> conflicts = (List<?>) view.get("conflicts");

        assertThat(conflicts).hasSize(1);
        assertThat(((Map<?, ?>) conflicts.get(0)).get("category")).isEqualTo("重复用药");
        assertThat(view.get("hasHighRisk")).isEqualTo(true);
    }

    @Test
    void emptyPlanListIsNotReportedAsSafe() {
        when(planService.listByElderId(7L)).thenReturn(List.of());

        Map<String, Object> view = service.safetyView(7L);

        assertThat((List<?>) view.get("activePlans")).isEmpty();
        assertThat((List<?>) view.get("conflicts")).isEmpty();
        assertThat(stats(view).get("planCount")).isEqualTo(0);
        assertThat(view.get("hasHighRisk")).isEqualTo(false);
    }

    @Test
    void gapHoursOnlyComesFromRuleText() {
        assertThat(DrugInteractionService.suggestGapHours("两者错开至少 2 小时服用")).isEqualTo(2);
        assertThat(DrugInteractionService.suggestGapHours("钙剂、铁剂至少间隔 4 小时")).isEqualTo(4);
        assertThat(DrugInteractionService.suggestGapHours("定期监测 INR，出现黑便立即就医")).isEqualTo(0);
        assertThat(DrugInteractionService.suggestGapHours(null)).isEqualTo(0);
        // 超出常识范围的小时数按 12 小时封顶，避免把提醒挪到第二天
        assertThat(DrugInteractionService.suggestGapHours("间隔 48 小时")).isEqualTo(12);
    }

    private Map<?, ?> stats(Map<String, Object> view) {
        return (Map<?, ?>) view.get("stats");
    }
}
