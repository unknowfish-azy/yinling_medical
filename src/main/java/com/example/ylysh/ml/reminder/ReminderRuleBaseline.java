package com.example.ylysh.ml.reminder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 提醒响应行为的规则基线（可复现、可解释、无外部依赖）。
 * <p>
 * 定位：路线图模型顺序中的第 1 环——在训练任何统计模型前，先给出一个
 * 规则可复现、指标可记录的基准。规则全部为纯函数，参数由 {@link RuleSet} 固定，
 * 同一份 {@link ReminderContext} 重复运行结果完全一致。
 * <p>
 * 三条硬约束：
 * <ol>
 *   <li><b>送达优先</b>：{@code delivered=false} 直接判 neutral，因为"没送到"不能算"没响应"；</li>
 *   <li><b>历史门槛</b>：历史窗口不足 {@value ReminderContext#MIN_HISTORY_DAYS} 天时，
 *       行为类规则不参与评分，并显式标注"基线未建立"；</li>
 *   <li><b>设备不背锅</b>：设备离线只作为"数据不可用"标记与少量上调，
 *       不得单独把用户判定为未响应。</li>
 * </ol>
 */
public final class ReminderRuleBaseline {

    /** 规则集版本，写入报告便于回溯 */
    public static final String VERSION = "reminder-rule-v1";

    /** 默认判定阈值（仅用于二值化，分数本身始终保留） */
    public static final double DEFAULT_THRESHOLD = 0.5;

    /** 规则集：编号、名称、默认权重、说明 */
    public record Rule(String id, String name, double weight, String description) {
        public Rule {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("规则 id 不能为空");
            }
            if (weight < 0) {
                throw new IllegalArgumentException("规则权重不能为负：" + id);
            }
        }
    }

    /** 可复现的规则配置 */
    public record RuleSet(String version, List<Rule> rules, double threshold,
                          double highLevel, double mediumLevel) {

        public static final RuleSet DEFAULT = new RuleSet(
                VERSION,
                List.of(
                        new Rule("R01", "历史响应率极低", 0.40,
                                "近窗口响应率低于 0.30 且历史窗口足够"),
                        new Rule("R02", "历史响应延迟偏高", 0.25,
                                "响应延迟均值超过 180 分钟"),
                        new Rule("R03", "历史响应波动大", 0.10,
                                "响应延迟标准差超过 120 分钟"),
                        new Rule("R04", "连续未响应", 0.30,
                                "连续未响应次数达到 2 次"),
                        new Rule("R05", "夜间/清晨时段", 0.10,
                                "提醒时段在 21:00-06:00 之间"),
                        new Rule("R06", "渠道与偏好不符", 0.08,
                                "本次提醒渠道与用户主动选择不一致"),
                        new Rule("R07", "交互频率下降", 0.10,
                                "近期交互频率较基线下降超过一半"),
                        new Rule("R08", "设备离线", 0.12,
                                "设备离线或最近离线超过 24 小时；仅作数据可用性提示，不单独定性")),
                DEFAULT_THRESHOLD,
                0.60,
                0.35);

        public RuleSet {
            rules = rules == null ? List.of() : List.copyOf(rules);
            if (threshold < 0 || threshold > 1) {
                throw new IllegalArgumentException("threshold 必须在 0-1 之间：" + threshold);
            }
            if (highLevel < mediumLevel) {
                throw new IllegalArgumentException("highLevel 必须不小于 mediumLevel");
            }
        }
    }

    private final RuleSet ruleSet;

    public ReminderRuleBaseline() {
        this(RuleSet.DEFAULT);
    }

    public ReminderRuleBaseline(RuleSet ruleSet) {
        if (ruleSet == null) {
            throw new IllegalArgumentException("ruleSet 不能为空");
        }
        this.ruleSet = ruleSet;
    }

    public RuleSet ruleSet() {
        return ruleSet;
    }

    /**
     * 对单条上下文评分。恒返回 {@code candidateOnly=true}。
     */
    public RuleDecision evaluate(ReminderContext context) {
        if (context == null) {
            throw new IllegalArgumentException("context 不能为空");
        }

        List<RuleHit> hits = new ArrayList<>();
        double score = 0;

        // 硬约束 1：未送达不判定未响应
        if (!context.delivered()) {
            return new RuleDecision(true, 0, RuleDecision.LEVEL_NEUTRAL, false,
                    ruleSet.threshold(), List.of(),
                    availability(context),
                    "提醒未送达，不能判定为未响应；请检查通道与免打扰设置。");
        }

        // 硬约束 2：历史窗口不足时行为类规则不参与
        if (!context.hasEnoughHistory()) {
            hits.add(new RuleHit("R00", "历史数据不足", 0,
                    "历史窗口 " + context.historyWindowDays() + " 天，不足 "
                            + ReminderContext.MIN_HISTORY_DAYS + " 天，行为类规则不参与；仅保留时段等弱信号"));
        } else {
            score += applyBehaviorRules(context, hits);
        }

        // 弱信号：不依赖历史窗口
        score += applyTimeRules(context, hits);
        score += applyPreferenceRules(context, hits);
        score += applyDeviceRules(context, hits);

        double normalized = Math.max(0, Math.min(1, score));
        String level = levelOf(normalized);
        boolean predicted = !RuleDecision.LEVEL_NEUTRAL.equals(level)
                && normalized >= ruleSet.threshold();

        return new RuleDecision(true, round(normalized), level, predicted,
                ruleSet.threshold(), hits, availability(context), note(level, hits));
    }

    /** 行为类规则（受历史窗口门槛保护） */
    private double applyBehaviorRules(ReminderContext context, List<RuleHit> hits) {
        double sum = 0;
        if (context.recentResponseRate() < 0.30) {
            sum += hit(hits, "R01", "近 " + context.historyWindowDays() + " 天响应率仅 "
                    + round(context.recentResponseRate()));
        }
        if (context.responseDelayMean() > 180) {
            sum += hit(hits, "R02", "响应延迟均值 " + round(context.responseDelayMean()) + " 分钟");
        }
        if (context.responseDelayStd() > 120) {
            sum += hit(hits, "R03", "响应延迟波动 " + round(context.responseDelayStd()) + " 分钟");
        }
        if (context.consecutiveMissed() >= 2) {
            sum += hit(hits, "R04", "连续未响应 " + context.consecutiveMissed() + " 次");
        }
        return sum;
    }

    /** 时段弱信号 */
    private double applyTimeRules(ReminderContext context, List<RuleHit> hits) {
        double sum = 0;
        int hour = context.planHour();
        if (hour >= 21 || hour <= 6) {
            sum += hit(hits, "R05", "提醒时段 " + hour + ":00 处于夜间/清晨");
        }
        return sum;
    }

    /** 用户偏好弱信号 */
    private double applyPreferenceRules(ReminderContext context, List<RuleHit> hits) {
        double sum = 0;
        if (!context.channelMatched()) {
            sum += hit(hits, "R06", "本次渠道与用户偏好（" + context.preferredChannel() + "）不一致");
        }
        if (context.interactionDelta() <= -0.5) {
            sum += hit(hits, "R07", "近期交互频率下降 " + round(Math.abs(context.interactionDelta())));
        }
        return sum;
    }

    /** 设备维度：只作可用性提示与小幅上调，不单独定性 */
    private double applyDeviceRules(ReminderContext context, List<RuleHit> hits) {
        double sum = 0;
        if (context.deviceOffline() || context.lastOfflineMinutes() > 1440) {
            sum += hit(hits, "R08", "设备离线，该维度数据不可用，需人工核实");
        }
        return sum;
    }

    private double hit(List<RuleHit> hits, String ruleId, String reason) {
        Rule rule = ruleSet.rules().stream()
                .filter(item -> item.id().equals(ruleId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("规则未注册：" + ruleId));
        hits.add(new RuleHit(rule.id(), rule.name(), rule.weight(), reason));
        return rule.weight();
    }

    private String levelOf(double score) {
        if (score >= ruleSet.highLevel()) {
            return RuleDecision.LEVEL_HIGH;
        }
        if (score >= ruleSet.mediumLevel()) {
            return RuleDecision.LEVEL_MEDIUM;
        }
        if (score > 0) {
            return RuleDecision.LEVEL_LOW;
        }
        return RuleDecision.LEVEL_NEUTRAL;
    }

    private String note(String level, List<RuleHit> hits) {
        if (RuleDecision.LEVEL_NEUTRAL.equals(level)) {
            return "待核实候选：当前证据不足以判定未响应。";
        }
        return "待核实候选（" + level + "）：命中 " + hits.size()
                + " 条规则，需人工核实，不代表用户真实未服药。";
    }

    private Map<String, Boolean> availability(ReminderContext context) {
        Map<String, Boolean> data = new LinkedHashMap<>();
        data.put("history", context.hasEnoughHistory());
        data.put("device", context.deviceDataAvailable() && !context.deviceOffline());
        data.put("delivery", context.delivered());
        return data;
    }

    private double round(double value) {
        return Math.round(value * 100) / 100.0;
    }
}
