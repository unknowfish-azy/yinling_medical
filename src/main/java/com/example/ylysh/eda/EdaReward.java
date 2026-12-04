package com.example.ylysh.eda;

/**
 * 单次运行的奖励函数（纯计算）。
 * <pre>
 * reward = 0.40·success + 0.15·evidence + 0.20·verify - 0.15·risk
 *          - 0.05·interventions/5 - 0.05·costNorm
 * </pre>
 * success 只由执行结果判定，不接受模型自评；最终裁剪到 [0,1]。
 * 权重集中在此处，离线回放做网格搜索时只改 {@code Weights}，不改公式。
 */
public final class EdaReward {

    public static final Weights DEFAULT = new Weights(0.40, 0.15, 0.20, 0.15, 0.05, 0.05);

    private EdaReward() {
    }

    public static double compute(boolean success, double evidenceSufficiency, double verifyPassRate,
                                 double riskPenalty, int interventions, double costNorm) {
        return compute(DEFAULT, success, evidenceSufficiency, verifyPassRate, riskPenalty, interventions, costNorm);
    }

    public static double compute(Weights w, boolean success, double evidenceSufficiency,
                                 double verifyPassRate, double riskPenalty,
                                 int interventions, double costNorm) {
        double reward = (success ? w.success : 0)
                + w.evidence * clamp01(evidenceSufficiency)
                + w.verify * clamp01(verifyPassRate)
                - w.risk * clamp01(riskPenalty)
                - w.intervention * (Math.max(0, interventions) / 5.0)
                - w.cost * clamp01(costNorm);
        return clamp01(reward);
    }

    private static double clamp01(double value) {
        if (Double.isNaN(value)) {
            return 0;
        }
        return Math.max(0, Math.min(1, value));
    }

    /** 权重版本化：回放实验换权重必须换版本号，否则指标不可比 */
    public record Weights(double success, double evidence, double verify,
                          double risk, double intervention, double cost) {

        public String version() {
            return String.format("w-%.2f-%.2f-%.2f-%.2f-%.2f-%.2f",
                    success, evidence, verify, risk, intervention, cost);
        }
    }
}
