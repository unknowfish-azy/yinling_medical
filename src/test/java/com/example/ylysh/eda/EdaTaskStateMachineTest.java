package com.example.ylysh.eda;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 状态机是任务一致性的底线：非法边必须拒绝，终态不可回退。
 */
class EdaTaskStateMachineTest {

    @Test
    @DisplayName("正常主链路：创建→入队→执行→成功")
    void mainPath() {
        EdaTaskStateMachine.assertCanTransit(EdaTaskStatus.CREATED, EdaTaskStatus.QUEUED);
        EdaTaskStateMachine.assertCanTransit(EdaTaskStatus.QUEUED, EdaTaskStatus.RUNNING);
        EdaTaskStateMachine.assertCanTransit(EdaTaskStatus.RUNNING, EdaTaskStatus.SUCCEEDED);
        assertTrue(EdaTaskStatus.SUCCEEDED.terminal());
    }

    @Test
    @DisplayName("高风险步骤：执行中可进入等待确认，确认后回到执行")
    void waitingConfirmation() {
        assertTrue(EdaTaskStateMachine.canTransit(EdaTaskStatus.RUNNING, EdaTaskStatus.WAITING_CONFIRMATION));
        assertTrue(EdaTaskStateMachine.canTransit(EdaTaskStatus.WAITING_CONFIRMATION, EdaTaskStatus.RUNNING));
        assertTrue(EdaTaskStateMachine.canTransit(EdaTaskStatus.WAITING_CONFIRMATION, EdaTaskStatus.QUEUED));
    }

    @Test
    @DisplayName("失败与超时可重试，但只能退回队列")
    void retryOnlyToQueue() {
        assertTrue(EdaTaskStateMachine.canTransit(EdaTaskStatus.FAILED, EdaTaskStatus.QUEUED));
        assertTrue(EdaTaskStateMachine.canTransit(EdaTaskStatus.TIMEOUT, EdaTaskStatus.QUEUED));
        assertFalse(EdaTaskStateMachine.canTransit(EdaTaskStatus.FAILED, EdaTaskStatus.RUNNING));
    }

    @Test
    @DisplayName("终态不可回退：成功/取消没有出边")
    void terminalHasNoExit() {
        assertTrue(EdaTaskStateMachine.next(EdaTaskStatus.SUCCEEDED).isEmpty());
        assertTrue(EdaTaskStateMachine.next(EdaTaskStatus.CANCELLED).isEmpty());
        assertThrows(IllegalStateException.class,
                () -> EdaTaskStateMachine.assertCanTransit(EdaTaskStatus.SUCCEEDED, EdaTaskStatus.QUEUED));
        assertThrows(IllegalStateException.class,
                () -> EdaTaskStateMachine.assertCanTransit(EdaTaskStatus.CANCELLED, EdaTaskStatus.RUNNING));
    }

    @Test
    @DisplayName("跳步与空值一律拒绝")
    void illegalJumps() {
        assertFalse(EdaTaskStateMachine.canTransit(EdaTaskStatus.CREATED, EdaTaskStatus.RUNNING));
        assertFalse(EdaTaskStateMachine.canTransit(EdaTaskStatus.QUEUED, EdaTaskStatus.SUCCEEDED));
        assertFalse(EdaTaskStateMachine.canTransit(null, EdaTaskStatus.QUEUED));
        assertThrows(IllegalStateException.class,
                () -> EdaTaskStateMachine.assertCanTransit(EdaTaskStatus.QUEUED, EdaTaskStatus.SUCCEEDED));
    }

    @Test
    @DisplayName("可取消范围：未结束且非终态")
    void cancellable() {
        assertTrue(EdaTaskStateMachine.cancellable(EdaTaskStatus.CREATED));
        assertTrue(EdaTaskStateMachine.cancellable(EdaTaskStatus.RUNNING));
        assertTrue(EdaTaskStateMachine.cancellable(EdaTaskStatus.WAITING_CONFIRMATION));
        assertFalse(EdaTaskStateMachine.cancellable(EdaTaskStatus.SUCCEEDED));
        assertEquals(4, EdaTaskStatus.terminalStatuses().size());
    }
}
