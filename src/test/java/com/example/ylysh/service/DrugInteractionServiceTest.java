package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 用药冲突检测单元测试：覆盖规则命中、重复用药与停用计划忽略。
 */
class DrugInteractionServiceTest {

    private final MedicationPlanService planService = mock(MedicationPlanService.class);
    private final DrugKnowledgeService knowledgeService = mock(DrugKnowledgeService.class);
    private final DrugInteractionService service = new DrugInteractionService(planService, knowledgeService);

    @Test
    @DisplayName("阿司匹林肠溶片 与已启用华法林应命中严重出血冲突")
    void shouldDetectHighRiskConflict() {
        when(planService.listByElderId(anyLong())).thenReturn(List.of(plan(1L, "华法林", 1)));

        Map<String, Object> result = service.check(1L, "阿司匹林肠溶片");

        assertEquals(true, result.get("hasHighRisk"));
        List<?> conflicts = (List<?>) result.get("conflicts");
        assertEquals(1, conflicts.size());
        Map<?, ?> conflict = (Map<?, ?>) conflicts.get(0);
        assertEquals("high", conflict.get("level"));
        assertEquals("出血风险", conflict.get("category"));
        assertTrue(String.valueOf(conflict.get("pair")).contains("华法林"));
    }

    @Test
    @DisplayName("同一成分以不同剂型重复添加时提示重复用药")
    void shouldDetectDuplicateMedicine() {
        when(planService.listByElderId(anyLong())).thenReturn(List.of(plan(2L, "阿司匹林肠溶片", 1)));

        Map<String, Object> result = service.check(1L, "阿司匹林");

        List<?> conflicts = (List<?>) result.get("conflicts");
        assertEquals(1, conflicts.size());
        Map<?, ?> conflict = (Map<?, ?>) conflicts.get(0);
        assertEquals("重复用药", conflict.get("category"));
        assertEquals("high", conflict.get("level"));
    }

    @Test
    @DisplayName("已停用的用药计划不参与冲突检测")
    void shouldIgnoreDisabledPlan() {
        when(planService.listByElderId(anyLong())).thenReturn(List.of(plan(3L, "华法林", 0)));

        Map<String, Object> result = service.check(1L, "阿司匹林肠溶片");

        assertEquals(false, result.get("hasHighRisk"));
        assertTrue(((List<?>) result.get("conflicts")).isEmpty());
    }

    @Test
    @DisplayName("空药品名不产生冲突")
    void blankMedicineShouldReturnEmpty() {
        when(planService.listByElderId(anyLong())).thenReturn(List.of(plan(4L, "华法林", 1)));

        Map<String, Object> result = service.check(1L, "  ");

        assertFalse((Boolean) result.get("hasHighRisk"));
        assertTrue(((List<?>) result.get("conflicts")).isEmpty());
    }

    private MedicationPlan plan(Long id, String medicineName, int status) {
        MedicationPlan plan = new MedicationPlan();
        plan.setId(id);
        plan.setMedicineName(medicineName);
        plan.setStatus(status);
        plan.setRemindTime(LocalTime.of(8, 0));
        return plan;
    }
}
