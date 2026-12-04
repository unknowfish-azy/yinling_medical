package com.example.ylysh.ml;

/**
 * 漂移计算的纯函数工具：分桶与 PSI，便于单元测试覆盖边界情况。
 */
public final class DriftMath {

    private static final double[] EXPECTED = {0.1, 0.2, 0.2, 0.2, 0.2, 0.1};

    private DriftMath() {
    }

    /** 训练集分位数边界分桶：≤第 1 个边界为 0 桶，>最后一个边界为 5 桶 */
    public static int bucketIndex(double value, double[] edges) {
        if (edges == null) {
            return 0;
        }
        for (int index = 0; index < edges.length; index++) {
            if (value <= edges[index]) {
                return index;
            }
        }
        return edges.length;
    }

    /** 正态近似下的 6 个等概率分桶，边界对应累积 10/30/50/70/90% */
    public static int normalBucket(double z) {
        if (z <= -1.2816) {
            return 0;
        }
        if (z <= -0.5244) {
            return 1;
        }
        if (z <= 0) {
            return 2;
        }
        if (z <= 0.5244) {
            return 3;
        }
        if (z <= 1.2816) {
            return 4;
        }
        return 5;
    }

    /** 人口稳定性指数：桶计数与基线比例的偏差，带极小值保护避免 log(0) */
    public static double psi(int[] buckets, int total) {
        if (buckets == null || total <= 0) {
            return 0;
        }
        double value = 0;
        for (int index = 0; index < buckets.length; index++) {
            double actual = Math.max(buckets[index] * 1.0 / total, 1e-4);
            double expected = index < EXPECTED.length ? EXPECTED[index] : 1.0 / buckets.length;
            value += (actual - expected) * Math.log(actual / expected);
        }
        return Math.max(0, value);
    }
}
