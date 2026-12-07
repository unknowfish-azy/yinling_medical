package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.MedicationPlanVersion;
import com.example.ylysh.mapper.MedicationPlanMapper;
import com.example.ylysh.mapper.MedicationPlanVersionMapper;
import com.example.ylysh.service.impl.MedicationPlanServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 版本写入的拦截逻辑：更新前取快照、版本号加一、变更字段与操作人落库。
 * 用 mock mapper 验证行为，不依赖真实数据库。
 */
class MedicationPlanVersioningServiceTest {

    @Test
    @DisplayName("updateById 自动递增版本并写入历史快照")
    void shouldRecordVersionOnUpdate() throws Exception {
        MedicationPlanMapper mapper = mock(MedicationPlanMapper.class);
        MedicationPlanVersionMapper versionMapper = mock(MedicationPlanVersionMapper.class);

        MedicationPlan before = plan(1L, 3, "1片", LocalTime.of(8, 0));
        MedicationPlan after = plan(1L, 4, "2片", LocalTime.of(8, 0));
        when(mapper.selectById(1L)).thenReturn(before, after);
        when(mapper.updateById(any(MedicationPlan.class))).thenReturn(1);

        @SuppressWarnings("unchecked")
        ObjectProvider<DoseCheckService> doseCheckProvider = mock(ObjectProvider.class);
        when(doseCheckProvider.getIfAvailable()).thenReturn(null);
        MedicationPlanServiceImpl service = new MedicationPlanServiceImpl(
                versionMapper, new ObjectMapper(), doseCheckProvider, mock(DrugKnowledgeService.class));
        ReflectionTestUtils.setField(service, "baseMapper", mapper);

        MedicationPlan patch = new MedicationPlan();
        patch.setId(1L);
        patch.setDosage("2片");

        assertTrue(service.updateById(patch));

        ArgumentCaptor<MedicationPlanVersion> captor = ArgumentCaptor.forClass(MedicationPlanVersion.class);
        verify(versionMapper).insert(captor.capture());
        MedicationPlanVersion saved = captor.getValue();
        assertEquals(4, saved.getVersion());
        assertEquals("UPDATE", saved.getChangeType());
        assertEquals("dosage", saved.getChangedFields());
        assertEquals(1L, saved.getPlanId());
        assertTrue(saved.getAfterJson().contains("2片"));
    }

    private MedicationPlan plan(Long id, int version, String dosage, LocalTime time) {
        MedicationPlan plan = new MedicationPlan();
        plan.setId(id);
        plan.setElderId(10L);
        plan.setMedicineName("苯磺酸氨氯地平");
        plan.setDosage(dosage);
        plan.setRemindTime(time);
        plan.setStatus(1);
        plan.setUnitsPerDose(1);
        plan.setVersion(version);
        return plan;
    }
}