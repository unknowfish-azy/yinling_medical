package com.example.ylysh.eda;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 预算越界必须中止，而不是"跑完再说"。
 */
class EdaBudgetTest {

    @Test
    @DisplayName("步数用满后拒绝下一步")
    void stepLimit() {
        EdaBudget budget = new EdaBudget(2, 2, 10, 0);
        budget.beforeStep();
        budget.beforeStep();
        EdaBudget.Exceeded exceeded = assertThrows(EdaBudget.Exceeded.class, budget::beforeStep);
        assertEquals(EdaErrorCode.BUDGET_EXCEEDED, exceeded.code());
        assertEquals(2, budget.steps());
    }

    @Test
    @DisplayName("模型调用次数单独计数，且计入费用单元")
    void modelCallLimit() {
        EdaBudget budget = new EdaBudget(5, 1, 10, 0);
        budget.beforeModelCall();
        assertEquals(1, budget.modelCalls());
        assertEquals(1, budget.costUnits());
        EdaBudget.Exceeded exceeded = assertThrows(EdaBudget.Exceeded.class, budget::beforeModelCall);
        assertEquals(EdaErrorCode.BUDGET_EXCEEDED, exceeded.code());
    }

    @Test
    @DisplayName("费用单元超限即中止")
    void costLimit() {
        EdaBudget budget = new EdaBudget(5, 0, 3, 0);
        budget.charge(2);
        EdaBudget.Exceeded exceeded = assertThrows(EdaBudget.Exceeded.class, () -> budget.charge(2));
        assertEquals(EdaErrorCode.BUDGET_EXCEEDED, exceeded.code());
    }

    @Test
    @DisplayName("超过截止时间按超时处理，可重试")
    void deadline() {
        EdaBudget budget = new EdaBudget(5, 2, 10, System.currentTimeMillis() - 1);
        EdaBudget.Exceeded exceeded = assertThrows(EdaBudget.Exceeded.class, budget::beforeStep);
        assertEquals(EdaErrorCode.TIMEOUT, exceeded.code());
    }

    @Test
    @DisplayName("剩余步数不会为负")
    void remainingNeverNegative() {
        EdaBudget budget = new EdaBudget(1, 0, 0, 0);
        assertEquals(1, budget.remainingSteps());
        budget.beforeStep();
        assertEquals(0, budget.remainingSteps());
    }
}
