package com.example.ylysh.ml.reminder;

import java.util.List;
import java.util.Map;

/**
 * 规则基线对单次提醒的输出。
 * <p>
 * 安全边界：输出恒为 {@code candidateOnly=true}，即"待核实候选"，
 * 不得直接当作"未响应事实"或医学结论。设备离线、数据缺失等维度
 * 通过 {@link #dataAvailability()} 显式暴露，不默认归因用户。
 *
 * @param candidateOnly       恒为 true
 * @param score               0~1 的未响应倾向分
 * @param level               high / medium / low / neutral
 * @param predictedUnresponsive 是否预测为未响应（score ≥ 阈值且非 neutral）
 * @param threshold           判定阈值
 * @param matchedRules        命中的规则
 * @param dataAvailability    各数据维度可用性
 * @param note                给人看的说明
 */
public record RuleDecision(
        boolean candidateOnly,
        double score,
        String level,
        boolean predictedUnresponsive,
        double threshold,
        List<RuleHit> matchedRules,
        Map<String, Boolean> dataAvailability,
        String note) {

    public static final String LEVEL_HIGH = "high";
    public static final String LEVEL_MEDIUM = "medium";
    public static final String LEVEL_LOW = "low";
    public static final String LEVEL_NEUTRAL = "neutral";

    public RuleDecision {
        matchedRules = matchedRules == null ? List.of() : List.copyOf(matchedRules);
        dataAvailability = dataAvailability == null ? Map.of() : Map.copyOf(dataAvailability);
    }
}
