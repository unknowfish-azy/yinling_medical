package com.example.ylysh.depth;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 不确定性量化：把"一个风险分"变成"一个区间 + 一句敢不敢下结论"。
 * <p>
 * 为什么需要它：现在看板给出的是 0.61 这样的点估计，家属与社区会默认它精确。
 * 但 6 剂药里确认 4 剂、模型还缺 3 个特征时，0.61 与"不知道"其实离得很近。
 * 本类只做两件事：
 * <ol>
 *   <li>用 Wilson 区间给出依从率的置信范围（小样本下比正态近似稳）；</li>
 *   <li>把模型置信度、证据量、特征覆盖、校准误差折算成风险分区间，并给出"是否应当弃权"。</li>
 * </ol>
 * 弃权不是失败：在没有证据时明确说"不知道"，比给一个看起来很确定的数字更负责。
 */
public final class UncertaintyQuantifier {

    /** 95% 正态分位 */
    public static final double Z_95 = 1.96;

    /** 低于这个剂次数不出强结论（与项目里"无证据不下结论"的口径一致） */
    public static final int MIN_EVIDENCE = 8;

    /** 默认判定阈值，与 RiskModel.threshold 的常见取值一致 */
    public static final double DEFAULT_THRESHOLD = 0.5;

    /** 校准误差（ECE）超过此值开始放宽区间 */
    public static final double ECE_ALERT = 0.10;

    /** 校准误差超过此值直接弃权：概率已经不可用于决策 */
    public static final double ECE_BLOCK = 0.18;

    private UncertaintyQuantifier() {
    }

    /** 闭区间；lower/upper 均为 0~1 */
    public record Interval(double lower, double upper) {

        public double width() {
            return upper - lower;
        }

        public boolean contains(double value) {
            return value >= lower && value <= upper;
        }

        /** 区间跨过某个阈值：说明落点不确定，不能断言"高风险/低风险" */
        public boolean crosses(double value) {
            return lower <= value && value <= upper;
        }
    }

    /**
     * 一次不确定性评估的结果。
     *
     * @param point            风险分点估计（0~1）
     * @param riskInterval     风险分的近似置信区间
     * @param adherenceInterval 依从率的 Wilson 区间（由确认/已知剂次算出）
     * @param confidence       高 / 中 / 低
     * @param abstain          是否建议弃权（不下强结论）
     * @param reasons          弃权或降级的理由，逐条可读
     */
    public record Assessment(double point, Interval riskInterval, Interval adherenceInterval,
                             String confidence, boolean abstain, List<String> reasons, String text) {

        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("point", round(point, 3));
            data.put("lower", round(riskInterval.lower(), 3));
            data.put("upper", round(riskInterval.upper(), 3));
            data.put("width", round(riskInterval.width(), 3));
            data.put("adherenceLower", round(adherenceInterval.lower(), 3));
            data.put("adherenceUpper", round(adherenceInterval.upper(), 3));
            data.put("confidence", confidence);
            data.put("abstain", abstain);
            data.put("reasons", reasons);
            data.put("text", text);
            return data;
        }
    }

    /**
     * Wilson 得分区间：小样本与极端比例下比 p±z√(p(1-p)/n) 更稳，不会算出负数或超过 1。
     *
     * @param successes 成功数（本项目中为已确认剂次）
     * @param n         总数（已知结果剂次）
     */
    public static Interval wilson(int successes, int n, double z) {
        if (n <= 0) {
            // 没有样本时不确定性是满的，返回 [0,1] 而不是 [0,0]
            return new Interval(0, 1);
        }
        int s = Math.max(0, Math.min(successes, n));
        double p = s / (double) n;
        double z2 = z * z;
        double denom = 1 + z2 / n;
        double center = (p + z2 / (2.0 * n)) / denom;
        double margin = z / denom * Math.sqrt(p * (1 - p) / n + z2 / (4.0 * n * n));
        return new Interval(clamp(center - margin), clamp(center + margin));
    }

    /**
     * 共形预测的分位数：给定校准集上的不符合度分数，返回 1-alpha 覆盖率所需的分位。
     * <p>
     * 样本太少导致无法达到目标覆盖率时返回正无穷——此时应弃权，而不是假装有保证。
     */
    public static double conformalQuantile(List<Double> scores, double alpha) {
        if (scores == null || scores.isEmpty()) {
            return Double.POSITIVE_INFINITY;
        }
        List<Double> sorted = new ArrayList<>(scores);
        sorted.sort(Double::compareTo);
        int n = sorted.size();
        int k = (int) Math.ceil((n + 1) * (1 - alpha));
        if (k > n) {
            return Double.POSITIVE_INFINITY;
        }
        return sorted.get(Math.max(0, k - 1));
    }

    /**
     * 综合评估：风险分 + 证据量 + 特征完整性 + 校准误差。
     *
     * @param point             风险分点估计（0~1）
     * @param threshold         判定阈值
     * @param known             已知结果剂次（确认 + 漏服）
     * @param confirmed         已确认剂次
     * @param featuresComplete  模型是否覆盖当前全部特征
     * @param calibrationEce    校准误差（无则传 0）
     */
    public static Assessment assess(double point, double threshold, int known, int confirmed,
                                    boolean featuresComplete, double calibrationEce) {
        List<String> reasons = new ArrayList<>();
        double p = clamp(point);
        if (known <= 0) {
            reasons.add("窗口内没有任何确认或漏服记录，无法判断");
            return new Assessment(p, new Interval(0, 1), new Interval(0, 1), "无", true, reasons,
                    "还没有任何确认或漏服记录，暂不下结论。");
        }

        Interval adherence = wilson(confirmed, known, Z_95);

        // 风险分区间的半宽：二项标准误为主，特征缺失与校准误差各加一点惩罚
        double base = Math.sqrt(Math.max(p * (1 - p), 1e-6) / known) * Z_95;
        double penalty = 0;
        if (!featuresComplete) {
            penalty += 0.05;
            reasons.add("模型未覆盖当前全部特征，区间已放宽");
        }
        if (calibrationEce > ECE_ALERT) {
            penalty += Math.min(0.10, calibrationEce * 0.5);
            reasons.add("概率校准误差偏高（ECE=" + round(calibrationEce, 3) + "），区间已放宽");
        }
        double half = Math.min(0.5, base + penalty);
        Interval risk = new Interval(clamp(p - half), clamp(p + half));

        String confidence;
        if (known >= 30 && featuresComplete && calibrationEce <= 0.05) {
            confidence = "高";
        } else if (known >= MIN_EVIDENCE) {
            confidence = "中";
        } else {
            confidence = "低";
        }

        boolean abstain = known < MIN_EVIDENCE || risk.crosses(threshold) || calibrationEce > ECE_BLOCK;
        if (known < MIN_EVIDENCE) {
            reasons.add("证据仅 " + known + " 剂，少于 " + MIN_EVIDENCE + " 剂的最低要求");
        }
        if (risk.crosses(threshold)) {
            reasons.add("风险区间跨过判定阈值 " + round(threshold, 2) + "，无法确定落在哪一侧");
        }
        if (calibrationEce > ECE_BLOCK) {
            reasons.add("校准误差过大，概率值不宜直接用于决策");
        }

        String text = buildText(p, risk, adherence, known, confidence, abstain, threshold);
        return new Assessment(p, risk, adherence, confidence, abstain, reasons, text);
    }

    private static String buildText(double point, Interval risk, Interval adherence,
                                    int known, String confidence, boolean abstain, double threshold) {
        StringBuilder text = new StringBuilder();
        text.append("依从率 ").append(percent(adherence.lower())).append(" ~ ").append(percent(adherence.upper()))
                .append("（").append(known).append(" 剂已知结果），风险分 ")
                .append(round(point, 2)).append("（区间 ")
                .append(round(risk.lower(), 2)).append(" ~ ").append(round(risk.upper(), 2)).append("）。");
        if (abstain) {
            text.append("当前证据不足以给出确定结论，建议先补齐确认记录再判断。");
        } else {
            text.append("置信度").append(confidence).append("，可据此排序；这是辅助判断，不替代医嘱。");
        }
        if (risk.crosses(threshold)) {
            text.append("注意：区间跨过 ").append(round(threshold, 2)).append(" 阈值。");
        }
        return text.toString();
    }

    private static String percent(double value) {
        return Math.round(value * 100) + "%";
    }

    private static double clamp(double value) {
        if (Double.isNaN(value)) {
            return 0;
        }
        return Math.max(0, Math.min(1, value));
    }

    private static double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }
}
