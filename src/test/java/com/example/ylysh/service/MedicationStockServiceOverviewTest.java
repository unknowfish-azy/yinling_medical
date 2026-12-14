package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 库存总览回归：问「药都还剩多少」要能看到每种在服药的余量，
 * 不能像低库存告警那样只返回「快用完」的几味药。
 */
@ExtendWith(MockitoExtension.class)
class MedicationStockServiceOverviewTest {

    @Mock
    private MedicationPlanService medicationPlanService;

    @Mock
    private ElderService elderService;

    @Mock
    private CommunityWorkOrderService communityWorkOrderService;

    @InjectMocks
    private MedicationStockService stockService;

    private static MedicationPlan plan(String name, Integer stock, int units,
                                       String time, int status) {
        MedicationPlan plan = new MedicationPlan();
        plan.setId((long) (Math.random() * 100000));
        plan.setElderId(7L);
        plan.setMedicineName(name);
        plan.setStockQuantity(stock);
        plan.setUnitsPerDose(units);
        plan.setRemindTime(LocalTime.parse(time));
        plan.setStatus(status);
        return plan;
    }

    @Test
    @DisplayName("每种在服药都返回一行，未登记库存的也要列出并标注")
    void shouldListEveryEnabledMedicine() {
        when(medicationPlanService.listByElderId(7L)).thenReturn(List.of(
                plan("感冒冲剂", 6, 1, "09:00", MedicationPlan.STATUS_ENABLED),
                plan("感冒冲剂", 6, 1, "20:00", MedicationPlan.STATUS_ENABLED),
                plan("华法林", null, 1, "08:00", MedicationPlan.STATUS_ENABLED),
                plan("已停用药", 10, 1, "12:00", MedicationPlan.STATUS_DISABLED)));

        List<Map<String, Object>> rows = stockService.stockOverview(7L);

        assertEquals(2, rows.size(), "停用计划不应出现在库存总览里");
        Map<String, Object> first = rows.get(0);
        assertEquals("感冒冲剂", first.get("medicineName"));
        assertEquals(2, first.get("timesPerDay"));
        assertEquals(2, first.get("dailyUse"));
        assertEquals(3, first.get("daysLeft"));
        assertTrue((Boolean) first.get("stockRegistered"));

        Map<String, Object> second = rows.get(1);
        assertEquals("华法林", second.get("medicineName"));
        assertFalse((Boolean) second.get("stockRegistered"));
        assertNull(second.get("daysLeft"));
        assertNull(second.get("stockQuantity"));
    }

    @Test
    @DisplayName("没有启用中的计划时返回空列表")
    void shouldReturnEmptyWhenNoEnabledPlan() {
        when(medicationPlanService.listByElderId(7L)).thenReturn(List.of(
                plan("已停用药", 10, 1, "12:00", MedicationPlan.STATUS_DISABLED)));

        assertTrue(stockService.stockOverview(7L).isEmpty());
    }
}