package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 主动对话开场白的措辞生成。
 * <p>
 * 刻意不用大模型：这段话会在家属没提问的情况下主动出现，一旦数字说错，
 * 家属无从核对，信任成本比"话术不漂亮"高得多。所以只做模板拼接，
 * 每个数字都从 {@code RiskScoringService} 与台账里原样取，并把依据单独存一份（{@code facts}）。
 * <p>
 * 纯函数，不碰数据库，便于逐条断言。
 */
public final class ProactiveDialogComposer {

    /**
     * 点名「最容易漏的那一顿」的概率下限。
     * 低于这个值时模型其实认为不太会漏，说出来反而像在制造焦虑，
     * 不如不提——「最容易漏」这种话必须撑得住。
     */
    private static final int PEAK_MIN_PROBABILITY = 20;

    private ProactiveDialogComposer() {
    }

    /**
     * @param elderName 老人姓名
     * @param risk      {@code RiskScoringService.analyze} 的返回值
     * @param missed    近 14 天疑似 + 严重漏服次数
     */
    public static Composed compose(String elderName, Map<String, Object> risk, long missed) {
        String name = elderName == null || elderName.isBlank() ? "这位老人" : elderName;
        int score = intOf(risk == null ? null : risk.get("score"));
        String level = risk == null || risk.get("level") == null ? "—" : String.valueOf(risk.get("level"));
        // 等级文案由 RiskScoringService 给，这里直接沿用它的判定，
        // 不另立一套分数线——系统里"高风险"只能有一个定义
        boolean critical = level.contains("高");

        StringBuilder text = new StringBuilder();
        text.append(name).append("今天风险分 ").append(score)
                .append("（").append(level).append("）。");

        Map<String, Object> stats = mapOf(risk == null ? null : risk.get("stats"));
        List<String> facts = new ArrayList<>();
        facts.add("风险分=" + score);
        facts.add("等级=" + level);

        int due = intOf(stats.get("due"));
        // 字段名必须与 RiskScoringService 的 stats 一致：confirmed 才是"已确认剂次"
        int confirmed = intOf(stats.get("confirmed"));
        double adherence = doubleOf(stats.get("adherence"));
        if (due > 0) {
            text.append("近 14 天应服 ").append(due).append(" 剂，已确认 ").append(confirmed).append(" 剂");
            facts.add("应服=" + due);
            facts.add("已确认=" + confirmed);
            if (adherence >= 0) {
                text.append("（依从率 ").append(oneDecimal(adherence)).append("%）");
                facts.add("依从率=" + oneDecimal(adherence) + "%");
            }
            text.append("，");
        } else {
            text.append("近 14 天没有启用中的用药计划，");
            facts.add("应服=0");
        }
        text.append("漏服 ").append(missed).append(" 次。");
        facts.add("漏服=" + missed);

        // 未来 24 小时最可能漏的那一顿：有就点名，没有就不提，不编
        Map<String, Object> forecast = mapOf(risk == null ? null : risk.get("forecast"));
        Object peakAt = forecast.get("peakAt");
        Object peakMedicine = forecast.get("peakMedicine");
        int peakProbability = intOf(forecast.get("peakProbability"));
        if (peakAt != null && !"—".equals(String.valueOf(peakAt))
                && peakProbability >= PEAK_MIN_PROBABILITY) {
            text.append("未来 24 小时最容易漏的是 ").append(peakAt).append(" 的")
                    .append(peakMedicine).append("（概率 ").append(peakProbability).append("%）。");
            facts.add("峰值=" + peakAt + " " + peakMedicine + " " + peakProbability + "%");
        }

        text.append(critical
                ? "这种情况我建议今天就联系一次，要我先转社区护士上门，还是先看这两天的记录？"
                : "要不要我把这两天的记录拉出来，一起看是哪几顿没跟上？");

        List<String> suggestions = new ArrayList<>();
        if (critical) {
            suggestions.add("帮我转社区护士上门");
        }
        suggestions.add("看她最近 7 天的记录");
        suggestions.add(critical ? "这几顿漏的是什么药" : "今天该吃什么药");
        suggestions.add("这个风险分是怎么算的");

        facts.add("依据=风险评分五维 + 应服剂次台账");

        String title = critical ? "今天先看这一位：" + name : "今天的用药小结：" + name;
        // 能走到这里说明已经触发预警，最低也是 warning——不然会出现"已预警但级别 info"的自相矛盾
        String severity = critical ? "critical" : "warning";
        return new Composed(title, text.toString(), String.join("；", facts), suggestions, severity);
    }

    /**
     * @param title       对话标题
     * @param content     开场白
     * @param facts       依据清单（分号分隔）
     * @param suggestions 快捷回复
     * @param severity    info / warning / critical
     */
    public record Composed(String title, String content, String facts,
                           List<String> suggestions, String severity) {
    }

    private static int intOf(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static double doubleOf(Object value) {
        return value instanceof Number number ? number.doubleValue() : -1;
    }

    private static String oneDecimal(double value) {
        return String.format("%.1f", value);
    }

    private static Map<String, Object> mapOf(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach((key, item) -> copy.put(String.valueOf(key), item));
        return copy;
    }
}
