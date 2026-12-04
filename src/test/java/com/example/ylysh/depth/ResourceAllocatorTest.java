package com.example.ylysh.depth;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 资源分配：最优解必须真的优于按风险截断，空输入与非法值不能抛异常。
 */
class ResourceAllocatorTest {

    private static ResourceAllocator.Candidate candidate(long id, double gain, int cost, double risk) {
        return new ResourceAllocator.Candidate(id, "老人" + id, gain, cost, risk);
    }

    @Test
    void optimalShouldBeatRiskFirstWhenHighRiskIsLowYield() {
        // 风险最高的两位各占 6 分钟、收益 6；低风险的 C 占 10 分钟、收益 10
        List<ResourceAllocator.Candidate> candidates = List.of(
                candidate(1, 6, 6, 0.9),
                candidate(2, 6, 6, 0.8),
                candidate(3, 10, 10, 0.1));

        ResourceAllocator.Result result = ResourceAllocator.allocate(candidates, 10);

        assertEquals(6.0, result.riskFirst().totalGain(), 1e-6);
        assertEquals(1, result.riskFirst().items().size());
        assertEquals(10.0, result.optimal().totalGain(), 1e-6);
        assertEquals(1, result.optimal().items().size());
        assertEquals(3, result.optimal().items().get(0).id());
        assertTrue(result.liftVsRisk() > 60, "提升应超过 60%，实际 " + result.liftVsRisk());
    }

    @Test
    void optimalShouldPackMultipleCheapItems() {
        // 三件各 4 分钟、收益 3，容量 12 → 最优应全部装下
        List<ResourceAllocator.Candidate> candidates = List.of(
                candidate(1, 3, 4, 0.2),
                candidate(2, 3, 4, 0.3),
                candidate(3, 3, 4, 0.4));
        ResourceAllocator.Result result = ResourceAllocator.allocate(candidates, 12);
        assertEquals(3, result.optimal().items().size());
        assertEquals(9.0, result.optimal().totalGain(), 1e-6);
        assertEquals(12, result.optimal().used());
    }

    @Test
    void noCapacityShouldReturnEmptyPlan() {
        ResourceAllocator.Result result = ResourceAllocator.allocate(List.of(candidate(1, 5, 5, 0.5)), 0);
        assertEquals(0, result.optimal().items().size());
        assertEquals(0.0, result.optimal().totalGain(), 1e-6);
        assertTrue(result.text().contains("暂不生成方案"));
    }

    @Test
    void capacityMustBeMinutesNotSlots() {
        // 回归：调用方曾把容量折算成"人次"再传进来（360 分钟 / 20 分钟 = 18），
        // 而求解器按分钟累加 cost，18 装不下一次 20 分钟的上门，任何参数都返回 0 覆盖。
        // 这里把这个契约钉住：传分钟能装下，传人次装不下。
        List<ResourceAllocator.Candidate> candidates = List.of(candidate(1, 60, 20, 0.34));

        ResourceAllocator.Result byMinutes = ResourceAllocator.allocate(candidates, 360);
        assertEquals(1, byMinutes.optimal().items().size(), "按分钟传容量时应能覆盖 1 位");

        ResourceAllocator.Result bySlots = ResourceAllocator.allocate(candidates, 18);
        assertEquals(0, bySlots.optimal().items().size(), "把人次当容量会把候选人全部挡在外面");
    }

    @Test
    void emptyOrIllegalInputShouldNotThrow() {
        ResourceAllocator.Result empty = ResourceAllocator.allocate(List.of(), 60);
        assertEquals(0, empty.optimal().items().size());

        // 负收益按 0 处理：收益为 0 的候选不该占用资源
        ResourceAllocator.Result illegal = ResourceAllocator.allocate(
                List.of(new ResourceAllocator.Candidate(1, "x", -5, 0, 0.5)), 10);
        assertEquals(0.0, illegal.optimal().totalGain(), 1e-6);
        assertEquals(0, illegal.optimal().used());
        assertEquals(0, illegal.optimal().items().size());
    }

    @Test
    void zeroCostItemShouldStillBeCountedWithMinuteFloor() {
        ResourceAllocator.Result result = ResourceAllocator.allocate(
                List.of(new ResourceAllocator.Candidate(1, "免费", 4, 0, 0.5)), 10);
        assertEquals(1, result.optimal().items().size());
        assertEquals(4.0, result.optimal().totalGain(), 1e-6);
    }
}
