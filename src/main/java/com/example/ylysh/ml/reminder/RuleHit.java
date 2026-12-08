package com.example.ylysh.ml.reminder;

/**
 * 一条被触发的规则命中记录。
 *
 * @param ruleId 规则编号
 * @param name   规则名称
 * @param weight 对"未响应"概率的贡献权重（≥0）
 * @param reason 命中原因（人话，供审计与前端展示）
 */
public record RuleHit(String ruleId, String name, double weight, String reason) {
}
