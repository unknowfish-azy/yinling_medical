package com.example.ylysh.service;

import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.mapper.DoseTaskMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 单次用药取消回归：只允许取消「待服」这一剂，已结算的历史剂次不能被改写。
 */
@ExtendWith(MockitoExtension.class)
class DoseTaskServiceCancelDoseTest {

    @Mock
    private DoseTaskMapper doseTaskMapper;

    @Mock
    private MedicationEventService medicationEventService;

    @InjectMocks
    private DoseTaskService doseTaskService;

    private static DoseTask task(int status) {
        DoseTask task = new DoseTask();
        task.setId(11L);
        task.setElderId(7L);
        task.setPlanId(3L);
        task.setMedicineName("感冒冲剂");
        task.setDosage("1袋");
        task.setDueDate(LocalDate.now().plusDays(1));
        task.setDueTime(LocalTime.of(9, 0));
        task.setStatus(status);
        return task;
    }

    @Test
    @DisplayName("待服剂次可以取消，并写入取消事件")
    void shouldCancelPendingDose() {
        when(doseTaskMapper.selectById(11L)).thenReturn(task(DoseTask.STATUS_PENDING));
        when(doseTaskMapper.update(any(), any())).thenReturn(1);

        assertTrue(doseTaskService.cancelDose(11L, "家属取消本次用药"));
        verify(doseTaskMapper).update(any(), any());
    }

    @Test
    @DisplayName("已服剂次不能再取消，避免改写历史依从率")
    void shouldNotCancelTakenDose() {
        when(doseTaskMapper.selectById(11L)).thenReturn(task(DoseTask.STATUS_TAKEN));

        assertFalse(doseTaskService.cancelDose(11L, "误操作"));
        verify(doseTaskMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("并发下已被结算时条件更新失败，返回 false")
    void shouldReturnFalseWhenAlreadySettled() {
        when(doseTaskMapper.selectById(11L)).thenReturn(task(DoseTask.STATUS_PENDING));
        when(doseTaskMapper.update(any(), any())).thenReturn(0);

        assertFalse(doseTaskService.cancelDose(11L, "并发结算"));
    }

    @Test
    @DisplayName("剂次不存在时直接返回 false")
    void shouldReturnFalseWhenTaskMissing() {
        when(doseTaskMapper.selectById(11L)).thenReturn(null);

        assertFalse(doseTaskService.cancelDose(11L, null));
    }
}