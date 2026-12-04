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
 * <p>
 * <b>特征集 v2（15 维）</b>：在 11 维语音行为特征之外再计入两个模态——
 * <ul>
 *   <li><b>设备 / 物联网</b>：近 7 天心率异常、跌倒、夜间开盒（{@code heartAlert7} /
 *       {@code fall7} / {@code nightBox7}）；</li>
 *   <li><b>图像</b>：近 14 天照片取证核验不一致率（{@code photoMismatch14}）。</li>
 * </ul>
 * 新增四维在历史样本里同样只回看"该时间点之前"的窗口，不引入未来信息。
 * 旧模型文件（11 维）仍可加载：{@link RiskModel} 按特征键对齐，缺失维度按均值处理（贡献为 0），
 * 模型卡会标出覆盖率；重新训练后自动补齐。
 * <p>
 * 没有设备或照片数据时，这四维取 0——表示"这一维没有证据"，而不是"老人低风险"。
 * 与漏服率类特征不同，这里不填先验值：把缺失当低风险会系统性低估风险。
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
        double weekend,
        double heartAlert7,
        double fall7,
        double nightBox7,
        double photoMismatch14) {

    /** 特征集版本号，写入模型文件，用于判断是否需要重新训练 */
    public static final String VERSION = "v2-15d";

    /** 特征英文键，与模型文件、前端展示保持一致 */
    public static final List<String> KEYS = List.of(
            "missed7", "missed14", "missed3", "missStreak", "pendingBefore", "alertRate7",
            "sameSlotMissRate14", "samePlanMissRate14", "evening", "earlyMorning", "weekend",
            "heartAlert7", "fall7", "nightBox7", "photoMismatch14");

    /** 特征中文名，用于模型卡与特征重要性图 */
    public static final List<String> NAMES = List.of(
            "近7天漏服率", "近14天漏服率", "近3天漏服率", "连续漏服次数", "近24h待确认",
            "近7天不适表达率", "同时段漏服率", "同药品漏服率", "晚间时段", "清晨时段", "周末",
            "近7天心率异常", "近7天跌倒", "近7天夜间开盒", "近14天取证不一致率");

    /** 每维所属模态，供前端按"行为 / 设备 / 图像"分组展示贡献 */
    public static final List<String> MODALITIES = List.of(
            "behavior", "behavior", "behavior", "behavior", "behavior", "voice",
            "behavior", "behavior", "time", "time", "time",
            "device", "device", "device", "image");

    /**
     * 11 维旧特征向量的便捷构造：新增四维置 0。
     * 保留它是为了让已有单测与外部脚本不必改动。
     */
    public RiskFeatures(double missed7, double missed14, double missed3, double missStreak,
                        double pendingBefore, double alertRate7, double sameSlotMissRate14,
                        double samePlanMissRate14, double evening, double earlyMorning,
                        double weekend) {
        this(missed7, missed14, missed3, missStreak, pendingBefore, alertRate7,
                sameSlotMissRate14, samePlanMissRate14, evening, earlyMorning, weekend,
                0, 0, 0, 0);
    }

    public double[] toVector() {
        return new double[]{
                missed7, missed14, missed3, missStreak, pendingBefore, alertRate7,
                sameSlotMissRate14, samePlanMissRate14, evening, earlyMorning, weekend,
                heartAlert7, fall7, nightBox7, photoMismatch14
        };
    }

    public static int size() {
        return KEYS.size();
    }

    /** 某一维中文名，供日志与模型卡使用 */
    public static String nameOf(String key) {
        int index = KEYS.indexOf(key);
        return index < 0 ? key : NAMES.get(index);
    }
}
