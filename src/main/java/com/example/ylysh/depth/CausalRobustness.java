package com.example.ylysh.depth;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 因果结论的稳健性检验：回答"这个效应有多容易被推翻"。
 * <p>
 * 项目已经用 DiD 与 PSM 给出了干预效应，但观察性结论永远可能被未观测混杂解释掉。
 * 与其等别人质疑，不如主动量化质疑的力度：
 * <ul>
 *   <li><b>E-value</b>：需要多强的未观测混杂（与处理、结局的关联强度）才能把效应完全解释为零；</li>
 *   <li><b>bias to nullify</b>：效应相当于几个标准误，本身是否已经跨过 0；</li>
 *   <li><b>负对照</b>：用一个理论上不该被干预影响的指标做安慰剂，若它也"显著改善"，
 *       说明改善来自共同趋势或测量偏差，而不是干预。</li>
 * </ul>
 * 三者都不改变点估计，只回答"这个数字经不经得起追问"。
 * <p>
 * 口径限制：E-value 对风险比严格成立；由均值差换算风险比是 VanderWeele 的近似做法，
 * 输出里会标注"近似"，不把它当成精确值。
 */
public final class CausalRobustness {

    /** 95% 正态分位 */
    public static final double Z_95 = 1.96;

    /** E-value 达到此值视为稳健 */
    public static final double E_VALUE_ROBUST = 2.0;

    /** E-value 达到此值视为中等稳健 */
    public static final double E_VALUE_MODERATE = 1.5;

    /** 负对照效应超过主效应的这个比例，视为被污染 */
    public static final double NEGATIVE_CONTROL_TOLERANCE = 0.5;

    /** 由标准化均值差换算风险比的系数（VanderWeele 近似） */
    private static final double LOG_RR_PER_SD = 0.91;

    private CausalRobustness() {
    }

    /** 风险比的 E-value；rr 小于 1 时先取倒数，结果与方向无关 */
    public static double eValueForRiskRatio(double rr) {
        if (Double.isNaN(rr) || rr <= 0) {
            return Double.NaN;
        }
        double r = rr < 1 ? 1 / rr : rr;
        return r + Math.sqrt(r * (r - 1));
    }

    /** 由均值差与标准差近似出 E-value（先换算成风险比，属于近似） */
    public static double eValueForMeanDifference(double diff, double sd) {
        if (Double.isNaN(diff) || Double.isNaN(sd) || sd <= 0) {
            return Double.NaN;
        }
        double standardized = Math.abs(diff) / sd;
        double rr = Math.exp(LOG_RR_PER_SD * standardized);
        return eValueForRiskRatio(rr);
    }

    /** 效应相当于几个标准误；小于 1.96 说明本身就不显著 */
    public static double biasToNullify(double estimate, double se) {
        if (Double.isNaN(estimate) || Double.isNaN(se) || se <= 0) {
            return Double.POSITIVE_INFINITY;
        }
        return Math.abs(estimate) / se;
    }

    /**
     * 负对照检验。
     *
     * @param effect     负对照结局上的"效应"
     * @param mainEffect 主结局上的效应
     */
    public record NegativeControl(double effect, double se, double ratio, boolean contaminated,
                                  String text) {

        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("effect", round(effect, 2));
            data.put("se", round(se, 2));
            data.put("ratio", round(ratio, 2));
            data.put("contaminated", contaminated);
            data.put("text", text);
            return data;
        }
    }

    /**
     * 若负对照也出现了与主效应同量级的变化，提示存在残余混杂或共同趋势。
     * 这不是证明结论错误，而是提醒"先别把功劳归给干预"。
     */
    public static NegativeControl negativeControl(double effect, double se, double mainEffect) {
        double ratio = Math.abs(mainEffect) < 1e-9 ? 0 : Math.abs(effect) / Math.abs(mainEffect);
        boolean contaminated = ratio >= NEGATIVE_CONTROL_TOLERANCE;
        String text = contaminated
                ? "负对照结局也出现了主效应约 " + Math.round(ratio * 100)
                        + "% 的变化，提示改善可能来自共同趋势或测量偏差，不能全部归因于干预。"
                : "负对照结局基本稳定（为主效应的 " + Math.round(ratio * 100)
                        + "%），未发现明显的共同趋势污染。";
        return new NegativeControl(effect, se, ratio, contaminated, text);
    }

    /**
     * 稳健性评估结果。
     *
     * @param eValue    E-value（越大越难被未观测混杂推翻）
     * @param biasSe    效应 / 标准误
     * @param verdict   robust / moderate / fragile / inconclusive
     * @param warnings  口径提醒
     */
    public record Assessment(double eValue, double biasSe, double riskRatio, String verdict,
                             NegativeControl negativeControl, List<String> warnings, String text) {

        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("eValue", Double.isFinite(eValue) ? round(eValue, 2) : null);
            data.put("biasSe", Double.isFinite(biasSe) ? round(biasSe, 2) : null);
            data.put("riskRatio", Double.isFinite(riskRatio) ? round(riskRatio, 2) : null);
            data.put("verdict", verdict);
            data.put("negativeControl", negativeControl == null ? null : negativeControl.toMap());
            data.put("warnings", warnings);
            data.put("text", text);
            return data;
        }
    }

    /**
     * 综合评估。
     *
     * @param effect   主效应（百分点）
     * @param se       标准误
     * @param sd       结局的标准差，用于换算风险比；未知传 0
     * @param ncEffect 负对照效应，未知传 null
     * @param ncSe     负对照标准误，未知传 null
     */
    public static Assessment assess(double effect, double se, double sd,
                                    Double ncEffect, Double ncSe) {
        List<String> warnings = new ArrayList<>();
        double biasSe = biasToNullify(effect, se);
        double eValue = sd > 0 ? eValueForMeanDifference(effect, sd) : Double.NaN;
        double rr = sd > 0 ? Math.exp(LOG_RR_PER_SD * Math.abs(effect) / sd) : Double.NaN;

        String verdict;
        if (!Double.isFinite(biasSe) || biasSe < Z_95) {
            verdict = "inconclusive";
        } else if (!Double.isFinite(eValue)) {
            verdict = "unknown";
        } else if (eValue >= E_VALUE_ROBUST) {
            verdict = "robust";
        } else if (eValue >= E_VALUE_MODERATE) {
            verdict = "moderate";
        } else {
            verdict = "fragile";
        }

        NegativeControl nc = null;
        if (ncEffect != null) {
            nc = negativeControl(ncEffect, ncSe == null ? 0 : ncSe, effect);
        }

        if (sd <= 0) {
            warnings.add("缺少结局标准差，无法换算 E-value，仅给出显著性判断");
        } else {
            warnings.add("E-value 由均值差近似换算为风险比后计算，属于粗略量级估计，不是精确检验");
        }
        warnings.add("稳健性检验只能说明结论有多容易被未观测混杂解释，不能证明因果成立");

        String text = buildText(verdict, eValue, biasSe, effect, nc);
        return new Assessment(eValue, biasSe, rr, verdict, nc, warnings, text);
    }

    private static String buildText(String verdict, double eValue, double biasSe,
                                    double effect, NegativeControl nc) {
        StringBuilder text = new StringBuilder();
        switch (verdict) {
            case "inconclusive" -> text.append("效应 ").append(round(effect, 1))
                    .append(" 个百分点仅相当于 ").append(round(biasSe, 2))
                    .append(" 个标准误，本身未跨过 0，暂不能认为有效。");
            case "robust" -> text.append("该效应需要强度至少 ").append(round(eValue, 2))
                    .append(" 的未观测混杂才能被完全解释为零，结论相对稳健。");
            case "moderate" -> text.append("该效应需要强度约 ").append(round(eValue, 2))
                    .append(" 的未观测混杂即可明显削弱，结论中等稳健。");
            case "fragile" -> text.append("该效应只需强度约 ").append(round(eValue, 2))
                    .append(" 的未观测混杂就可能被解释掉，结论较脆弱。");
            default -> text.append("当前信息不足以判断稳健性。");
        }
        if (nc != null) {
            text.append(nc.text());
        }
        return text.toString();
    }

    private static double round(double value, int digits) {
        if (!Double.isFinite(value)) {
            return value;
        }
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }
}
