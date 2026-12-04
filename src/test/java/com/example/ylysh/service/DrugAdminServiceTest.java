package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.mapper.DrugMasterMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 药品主数据维护：校验口径、删除保护、写完让缓存失效。
 * <p>
 * 重点不是 CRUD 本身，而是「哪些改动会让家属侧的校验突然失去依据」——这类必须拦住。
 */
class DrugAdminServiceTest {

    private final DrugMasterMapper mapper = mock(DrugMasterMapper.class);
    private final MedicationPlanService planService = mock(MedicationPlanService.class);
    private final DrugKnowledgeService knowledgeService = mock(DrugKnowledgeService.class);
    private final DrugAdminService service = new DrugAdminService(mapper, planService, knowledgeService);

    private DrugMaster input(String name) {
        DrugMaster drug = new DrugMaster();
        drug.setGenericName(name);
        drug.setCategory("降糖");
        drug.setCriticality("L1");
        return drug;
    }

    private MedicationPlan plan(String medicineName) {
        MedicationPlan plan = new MedicationPlan();
        plan.setId(9L);
        plan.setElderId(1L);
        plan.setMedicineName(medicineName);
        plan.setRemindTime(LocalTime.parse("08:00"));
        plan.setStatus(1);
        return plan;
    }

    @Test
    void createFillsDefaultsAndInvalidatesCache() {
        when(mapper.selectCount(any())).thenReturn(0L);

        DrugMaster saved = service.create(input("格列喹酮"));

        assertThat(saved.getIngredient()).isEqualTo("格列喹酮");
        assertThat(saved.getSource()).isEqualTo("管理端维护");
        assertThat(saved.getUpdatedAt()).isNotNull();
        verify(mapper).insert(any(DrugMaster.class));
        // 药师改完必须立即生效，否则要等 10 分钟缓存过期
        verify(knowledgeService).invalidate();
    }

    @Test
    void rejectsDuplicatedGenericName() {
        when(mapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> service.create(input("二甲双胍")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已存在");
        verify(mapper, never()).insert(any(DrugMaster.class));
    }

    @Test
    void rejectsUnknownCriticality() {
        when(mapper.selectCount(any())).thenReturn(0L);
        DrugMaster drug = input("格列喹酮");
        drug.setCriticality("P1");

        assertThatThrownBy(() -> service.create(drug))
                .hasMessageContaining("L1 / L2 / L3");
    }

    @Test
    void requiresDoseUnitWhenMaxDailyDosePresent() {
        when(mapper.selectCount(any())).thenReturn(0L);
        DrugMaster drug = input("格列喹酮");
        drug.setMaxDailyDose(new BigDecimal("30"));

        assertThatThrownBy(() -> service.create(drug))
                .hasMessageContaining("剂量单位");

        drug.setDoseUnit("mg");
        assertThat(service.create(drug).getMaxDailyDose()).isEqualByComparingTo("30");
    }

    @Test
    void refusesDeleteWhenActivePlanStillUsesIt() {
        DrugMaster existing = input("二甲双胍");
        existing.setId(3L);
        existing.setIngredient("二甲双胍");
        existing.setAliases("格华止");
        when(mapper.selectById(3L)).thenReturn(existing);
        when(planService.list(any(Wrapper.class))).thenReturn(List.of(plan("二甲双胍肠溶片")));

        assertThatThrownBy(() -> service.delete(3L))
                .hasMessageContaining("仍被")
                .hasMessageContaining("用药计划");
        verify(mapper, never()).deleteById(anyLong());
    }

    @Test
    void deletesUnusedDrugAndRefreshesCache() {
        DrugMaster existing = input("格列喹酮");
        existing.setId(4L);
        existing.setIngredient("格列喹酮");
        when(mapper.selectById(4L)).thenReturn(existing);
        when(planService.list(any(Wrapper.class))).thenReturn(List.of());

        service.delete(4L);

        verify(mapper).deleteById(4L);
        verify(knowledgeService).invalidate();
    }

    @Test
    void listMarksCatalogOverrideAndPlanUsage() {
        DrugMaster row = input("二甲双胍");
        row.setId(1L);
        row.setIngredient("二甲双胍");
        when(mapper.selectList(any())).thenReturn(List.of(row));
        when(planService.list(any(Wrapper.class))).thenReturn(List.of(plan("二甲双胍")));

        Map<String, Object> data = service.list("二甲", null, 1, 20);
        List<?> items = (List<?>) data.get("items");

        assertThat(data.get("total")).isEqualTo(1);
        assertThat(((Map<?, ?>) items.get(0)).get("planUsage")).isEqualTo(1);
        assertThat(((Map<?, ?>) items.get(0)).get("overridesCatalog")).isEqualTo(true);
    }
}
