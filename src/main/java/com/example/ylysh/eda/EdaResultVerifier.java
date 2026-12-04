package com.example.ylysh.eda;

/**
 * 结果校验：不看模型怎么说，只看每一步有没有拿到东西。
 * <pre>
 * evidenceSufficiency = 有数据的步骤 / 总步骤
 * verifyPassRate      = 成功步骤 / 总步骤
 * riskPenalty         = 命中 HIGH 的步骤 / 总步骤
 * </pre>
 * 三个值直接进 {@link EdaReward}，所以必须是可复算的整数比，不接受主观分。
 */
public final class EdaResultVerifier {

    private EdaResultVerifier() {
    }

    public record Verdict(double evidence, double verifyPass, double riskPenalty) {
    }

    public static Verdict evaluate(int totalSteps, int successSteps, int stepsWithData, int highRiskSteps) {
        if (totalSteps <= 0) {
            return new Verdict(0, 0, 0);
        }
        double evidence = (double) stepsWithData / totalSteps;
        double verify = (double) successSteps / totalSteps;
        double risk = (double) highRiskSteps / totalSteps;
        return new Verdict(clamp(evidence), clamp(verify), clamp(risk));
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }
}
