package com.example.ylysh.ml;

import java.util.List;

/**
 * 用药漏服风险模型的特征向量。
 * <p>
 * 所有特征都只使用"该次服药之前"的历史记录计算，保证训练与线上推理时不会看到未来信息。
 * 特征含义与顺序固定，模型文件中的 means/stds/weights 与 {@link #KEYS} 一一对应。
 * <p>
 * 刻意不放入"依从率"特征：它与漏服率完全线性相关（依从率 = 1 − 漏服率），
 * 同时放入会让逻辑回归系数互相抵消，降低可解释性。
 */
public record RiskFeatures(
        double missed7,
        double missed14,
        double missed3,
        double missStreak,
        double pendingBefore,
        double alertRate7,
        double sameSlotMissRate14,
        double samePlanMissRate14,
        double evening,
        double earlyMorning,
        double weekend) {

    /** 特征英文键，与模型文件、前端展示保持一致 */
    public static final List<String> KEYS = List.of(
            "missed7", "missed14", "missed3", "missStreak", "pendingBefore", "alertRate7",
            "sameSlotMissRate14", "samePlanMissRate14", "evening", "earlyMorning", "weekend");

    /** 特征中文名，用于模型卡与特征重要性图 */
    public static final List<String> NAMES = List.of(
            "近7天漏服率", "近14天漏服率", "近3天漏服率", "连续漏服次数", "近24h待确认",
            "近7天不适表达率", "同时段漏服率", "同药品漏服率", "晚间时段", "清晨时段", "周末");

    public double[] toVector() {
        return new double[]{
                missed7, missed14, missed3, missStreak, pendingBefore, alertRate7,
                sameSlotMissRate14, samePlanMissRate14, evening, earlyMorning, weekend
        };
    }

    public static int size() {
        return KEYS.size();
    }
}
