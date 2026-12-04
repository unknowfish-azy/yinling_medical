package com.example.ylysh.ml;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 漂移分桶与 PSI 的边界测试：覆盖重复分位边界、越界值与零分布。
 */
class DriftMathTest {

    @Test
    void bucketIndexShouldHandleDuplicatedEdges() {
        double[] edges = {1, 1, 2, 2, 3};
        // 值等于重复边界时落入第一个匹配桶，不会越界
        assertEquals(0, DriftMath.bucketIndex(1, edges));
        assertEquals(2, DriftMath.bucketIndex(2, edges));
        assertEquals(4, DriftMath.bucketIndex(3, edges));
        // 超出最大边界返回最后一个桶（edges.length，共 6 个桶）
        assertEquals(5, DriftMath.bucketIndex(99, edges));
    }

    @Test
    void normalBucketShouldCoverExtremes() {
        assertEquals(0, DriftMath.normalBucket(-9));
        assertEquals(2, DriftMath.normalBucket(0));
        assertEquals(5, DriftMath.normalBucket(9));
    }

    @Test
    void psiShouldBeZeroWhenDistributionMatchesBaseline() {
        int[] buckets = {10, 20, 20, 20, 20, 10};
        assertEquals(0, DriftMath.psi(buckets, 100), 1e-9);
    }

    @Test
    void psiShouldGrowWhenDistributionShifts() {
        int[] buckets = {60, 10, 10, 10, 5, 5};
        double psi = DriftMath.psi(buckets, 100);
        assertTrue(psi > 1.0, "明显偏移时 PSI 应显著大于 1");
        // 空样本不应抛异常
        assertEquals(0, DriftMath.psi(new int[]{0, 0, 0, 0, 0, 0}, 0));
    }
}
