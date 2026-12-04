package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 本地规则通道的答复合成：把工具结果讲成「结论 → 依据 → 建议」，而不是把摘要拼成一段。
 * <p>
 * 原先的合成方式是按工具顺序把每个 {@code summary} 用「。」连起来。工具摘要是写给日志和
 * 校验用的陈述句，直接拼给家属看会有两个问题：一是问什么不答什么（问"今天吃药了吗"，
 * 得到的是"应服 3 剂、已确认 1 剂、依从率 33.3%"），二是多意图会一次端上六套数据。
 * <p>
 * 这里的职责只有三件事：
 * <ul>
 *   <li>判断这个问题主要在问哪一项，把它放在第一句正面回答；</li>
 *   <li>最多再补一条真正相关的状态（异常/风险），其余数据不倾倒；</li>
 *   <li>控制长度，日内沟通一句话能看完。</li>
 * </ul>
 * 数字全部取自工具返回的 {@code data}，不在这里做任何推断。
 */
public final class AgentAnswerComposer {

    /** 正文字数上限（不含免责声明）。超过后在句子边界截断，避免把数字切成半截 */
    private static final int MAX_LENGTH = 200;

    private AgentAnswerComposer() {
    }

    /**
     * 合成一段答复。
     *
     * @param question    用户原问题，用于判断"主要在问什么"
     * @param results     本轮工具结果（每项是 {@code summary + data}）
     * @param elderName   老人称呼，可为空
     * @param hasPending  是否有待确认的写操作
     */
    public static String compose(String question, List<Map<String, Object>> results,
                                 String elderName, boolean hasPending) {
        String name = elderName == null || elderName.isBlank() ? "老人" : elderName;
        List<Map<String, Object>> usable = usable(results);
        if (usable.isEmpty()) {
            if (hasPending) {
                return "我可以直接把它转成社区工单，确认后立即派单。";
            }
            return "暂时没有查到相关数据，可以换个问法，比如「" + name + "最近的用药情况」。";
        }

        LinkedHashSet<String> disclaimers = new LinkedHashSet<>();
        for (Map<String, Object> result : usable) {
            disclaimers.addAll(AgentDisclaimer.collect(String.valueOf(result.get("summary"))));
        }

        // 没点明具体问题、又一次性查了三项以上（今日简报 / 综合体检）：做一段紧凑摘要，
        // 每项只给一句结论。否则主答一项、其余全丢，简报就缺了"有没有异常""风险趋势"两段。
        StringBuilder body = AgentIntentPlanner.tools(question).isEmpty() && usable.size() >= 3
                ? new StringBuilder(brief(usable))
                : singleAnswer(question, usable, name);

        if (hasPending) {
            appendSentence(body, "我可以直接把它转成社区工单，确认后立即派单。");
        }

        String text = trim(body.toString());
        if (!disclaimers.isEmpty()) {
            text = text + "。" + String.join("", disclaimers);
        }
        return text;
    }

    /** 只要摘要非空的工具结果 */
    private static List<Map<String, Object>> usable(List<Map<String, Object>> results) {
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> usable = new ArrayList<>();
        for (Map<String, Object> result : results) {
            if (result == null) {
                continue;
            }
            Object summary = result.get("summary");
            if (summary != null && !String.valueOf(summary).isBlank()
                    && !"null".equals(String.valueOf(summary))) {
                usable.add(result);
            }
        }
        return usable;
    }

    /**
     * 选出问题的主工具：先按关键词打分，分数相同按工具执行顺序；
     * 完全没分时取第一个结果（此时通常是页面兜底的综合画像）。
     */
    /** 单意图：主答一项，最多补一条相关状态 */
    private static StringBuilder singleAnswer(String question, List<Map<String, Object>> results,
                                              String name) {
        Map<String, Object> primary = primary(question, results);
        String primaryTool = toolOf(primary);
        StringBuilder body = new StringBuilder(render(primaryTool, primary, question, name));
        String supplement = supplement(primaryTool, results);
        if (!supplement.isBlank()) {
            appendSentence(body, supplement);
        }
        return body;
    }

    /** 多意图/简报：每项只给一句结论，拼成一段可一眼扫完的摘要 */
    private static String brief(List<Map<String, Object>> results) {
        List<String> parts = new ArrayList<>();
        boolean urgent = false;
        for (Map<String, Object> result : results) {
            Map<String, Object> data = data(result);
            switch (toolOf(result)) {
                case "plan.list" -> {
                    List<Map<String, Object>> plans = rows(data.get("plans"));
                    // 条数以工具给的 count 为准：列表可能只回近期几条
                    int count = integer(data.get("count"), plans.size());
                    parts.add(count <= 0 ? "暂无用药计划" : "在服 " + count + " 种药");
                }
                case "record.adherence" -> parts.add(adherenceHeadline(data));
                case "record.alerts" -> {
                    parts.add(alertsHeadline(data));
                    urgent |= integer(data.get("count"), 0) > 0;
                }
                case "risk.score" -> parts.add(riskHeadline(data));
                case "report.weekly" -> {
                    int days = integer(data.get("days"), 7);
                    Double rate = decimal(data.get("adherence"));
                    parts.add(rate == null ? "近 " + days + " 天暂无服药结果"
                            : "近 " + days + " 天依从率 " + formatRate(rate) + "%");
                }
                case "device.status" -> {
                    List<Map<String, Object>> devices = rows(data.get("devices"));
                    long offline = devices.stream()
                            .filter(device -> !Boolean.TRUE.equals(device.get("online")))
                            .count();
                    parts.add(devices.isEmpty() ? "未绑定设备"
                            : "设备 " + devices.size() + " 台" + (offline > 0 ? "，" + offline + " 台离线" : "，均在线"));
                }
                case "sos.pending" -> {
                    int count = integer(data.get("count"), 0);
                    parts.add(count <= 0 ? "无未处理呼救" : count + " 条未处理呼救");
                    urgent |= count > 0;
                }
                default -> {
                    String headline = firstClause(clean(result), 18);
                    if (!headline.isBlank()) {
                        parts.add(headline);
                    }
                }
            }
        }
        String body = "今天的照护情况：" + String.join("；", parts) + "。";
        return body + (urgent ? "建议先处理呼救与异常记录" : "按当前提醒节奏保持即可");
    }

    private static String adherenceHeadline(Map<String, Object> data) {
        int due = integer(data.get("due"), 0);
        int confirmed = integer(data.get("confirmed"), 0);
        Double rate = decimal(data.get("rate"));
        if (rate == null) {
            return due > 0 ? "还没有服药确认" : "暂无服药记录";
        }
        return "依从率 " + formatRate(rate) + "%（已确认 " + confirmed + "/" + due + " 剂）";
    }

    private static String alertsHeadline(Map<String, Object> data) {
        int days = integer(data.get("days"), 7);
        int count = integer(data.get("count"), 0);
        String window = days <= 1 ? "今天" : "近 " + days + " 天";
        return count <= 0 ? window + "无异常" : window + " " + count + " 条需关注";
    }

    private static String riskHeadline(Map<String, Object> data) {
        Integer score = integerOrNull(data.get("score"));
        if (score == null) {
            return "风险分暂无";
        }
        String level = text(data.get("level"));
        return "风险分 " + score + (level.isBlank() ? "" : "（" + level + "）");
    }

    /** 取摘要的第一句并按长度裁剪，用于简报里的一句话 */
    private static String firstClause(String text, int max) {
        if (text == null || text.isBlank()) {
            return "";
        }
        int end = text.indexOf('。');
        String clause = end > 0 ? text.substring(0, end) : text;
        return clip(clause, max);
    }

    private static Map<String, Object> primary(String question, List<Map<String, Object>> results) {        Map<String, Integer> scores = AgentIntentPlanner.scores(question);
        Map<String, Object> best = results.get(0);
        int bestScore = -1;
        for (Map<String, Object> result : results) {
            Integer score = scores.get(toolOf(result));
            int value = score == null ? 0 : score;
            if (value > bestScore) {
                bestScore = value;
                best = result;
            }
        }
        return best;
    }

    /** 补一条真正相关的状态：主答依从/计划时，若同期查出异常，用一句话带过 */
    private static String supplement(String primaryTool, List<Map<String, Object>> results) {
        if ("record.alerts".equals(primaryTool) || "sos.pending".equals(primaryTool)) {
            return "";
        }
        for (Map<String, Object> result : results) {
            if (!"record.alerts".equals(toolOf(result))) {
                continue;
            }
            Map<String, Object> data = data(result);
            int count = integer(data.get("count"), 0);
            if (count <= 0) {
                return "";
            }
            int days = integer(data.get("days"), 7);
            String window = days <= 1 ? "今天" : "近 " + days + " 天";
            return "另外，" + window + "有 " + count + " 条需关注记录。";
        }
        return "";
    }

    private static String render(String tool, Map<String, Object> result, String question, String name) {
        Map<String, Object> data = data(result);
        return switch (tool) {
            case "record.adherence" -> adherence(result, data, question, name);
            case "plan.list" -> plans(result, data);
            case "record.alerts" -> alerts(result, data);
            case "risk.score" -> risk(result, data);
            case "sos.pending" -> sos(result, data);
            case "report.weekly" -> weekly(result, data);
            case "device.status" -> device(result, data);
            case "location.track" -> location(result, data);
            case "knowledge.search" -> knowledge(result, data);
            default -> clean(result);
        };
    }

    private static String adherence(Map<String, Object> result, Map<String, Object> data,
                                    String question, String name) {
        int days = integer(data.get("days"), 1);
        int due = integer(data.get("due"), 0);
        int confirmed = integer(data.get("confirmed"), 0);
        int suspected = integer(data.get("suspected"), 0);
        int severe = integer(data.get("severe"), 0);
        int pending = integer(data.get("pending"), 0);
        Double rate = decimal(data.get("rate"));
        String window = days <= 1 ? "今天" : "近 " + days + " 天";

        if (due <= 0 && confirmed <= 0) {
            return window + "没有可判定的服药结果（应服 0 剂）";
        }
        // rate 为空表示系统还一条确认/漏服结果都没收到，不能写成 0%
        if (rate == null) {
            return window + "应服 " + due + " 剂，还没有收到服药确认记录。"
                    + "建议现在给" + name + "打个电话确认一下";
        }
        StringBuilder text = new StringBuilder(window).append("应服 ").append(due)
                .append(" 剂，已确认 ").append(confirmed)
                .append(" 剂，依从率 ").append(formatRate(rate)).append("%");
        int missed = suspected + severe;
        if (missed > 0) {
            text.append("，漏服 ").append(missed).append(" 次");
        }
        text.append("。");
        if (pending > 0) {
            text.append("还有 ").append(pending).append(" 条待确认，建议先核实这一部分");
        } else if (missed > 0) {
            text.append("建议把最容易漏的那顿设成双重提醒");
        } else {
            text.append("按当前提醒节奏保持即可");
        }
        return text.toString();
    }

    private static String plans(Map<String, Object> result, Map<String, Object> data) {
        List<Map<String, Object>> plans = rows(data.get("plans"));
        if (plans.isEmpty()) {
            return clean(result);
        }
        List<String> parts = new ArrayList<>();
        int critical = 0;
        for (int i = 0; i < plans.size() && i < 3; i++) {
            Map<String, Object> plan = plans.get(i);
            String time = text(plan.get("time"));
            String medicine = text(plan.get("medicineName"));
            String dosage = text(plan.get("dosage"));
            if ("L1".equals(text(plan.get("criticality")))) {
                critical++;
            }
            parts.add((time.isBlank() ? "" : time + " ") + medicine
                    + (dosage.isBlank() ? "" : " " + dosage));
        }
        StringBuilder summary = new StringBuilder("目前在服 ").append(plans.size()).append(" 种药：")
                .append(String.join("、", parts));
        if (plans.size() > 3) {
            summary.append(" 等");
        }
        if (critical > 0) {
            summary.append("，其中 ").append(critical).append(" 种是关键药");
        }
        summary.append("。建议按提醒时间提前分装，减少漏服");
        return summary.toString();
    }

    private static String alerts(Map<String, Object> result, Map<String, Object> data) {
        int count = integer(data.get("count"), 0);
        int days = integer(data.get("days"), 7);
        String window = days <= 1 ? "今天" : "近 " + days + " 天";
        if (count <= 0) {
            return window + "没有需关注的异常记录";
        }
        List<Map<String, Object>> items = rows(data.get("items"));
        String latest = items.isEmpty() ? "" : text(items.get(0).get("text"));
        StringBuilder summary = new StringBuilder(window).append("有 ").append(count)
                .append(" 条需关注记录");
        if (!latest.isBlank()) {
            summary.append("，最近一次说「").append(clip(latest, 24)).append("」");
        }
        summary.append("。建议先看这一条，必要时转社区工单");
        return summary.toString();
    }

    private static String risk(Map<String, Object> result, Map<String, Object> data) {
        Integer score = integerOrNull(data.get("score"));
        if (score == null) {
            return clean(result);
        }
        String level = text(data.get("level"));
        List<String> factors = strings(data.get("factors"));
        Map<String, Object> forecast = data.get("forecast") instanceof Map<?, ?> map
                ? castMap(map) : Map.of();
        Integer missed = integerOrNull(forecast.get("expectedMissed"));

        StringBuilder text = new StringBuilder("AI 风险分 ").append(score);
        if (!level.isBlank()) {
            text.append("（").append(level).append("）");
        }
        if (!factors.isEmpty()) {
            text.append("，主要因为 ").append(String.join("、", factors));
        }
        if (missed != null) {
            text.append("；未来 24 小时预计漏服 ").append(missed).append(" 次");
        }
        text.append("。");
        if (score >= 70) {
            text.append("建议尽快联系老人核实，必要时转社区工单");
        } else if (!factors.isEmpty()) {
            text.append("建议重点关注 ").append(factors.get(0));
        } else {
            text.append("按当前提醒节奏保持即可");
        }
        return text.toString();
    }

    private static String sos(Map<String, Object> result, Map<String, Object> data) {
        int count = integer(data.get("count"), 0);
        if (count <= 0) {
            return "当前没有未处理的呼救事件";
        }
        String latest = text(data.get("latestTime"));
        StringBuilder text = new StringBuilder("当前有 ").append(count).append(" 条未处理呼救");
        if (!latest.isBlank()) {
            text.append("，最近一次在 ").append(latest);
        }
        text.append("。建议尽快联系老人或社区网格员核实");
        return text.toString();
    }

    /** 周报/月报：一条结论把依从率、漏服与风险分说完 */
    private static String weekly(Map<String, Object> result, Map<String, Object> data) {
        int days = integer(data.get("days"), 7);
        int due = integer(data.get("due"), 0);
        int confirmed = integer(data.get("confirmed"), 0);
        int missed = integer(data.get("suspected"), 0) + integer(data.get("severe"), 0);
        Double rate = decimal(data.get("adherence"));
        Integer riskScore = integerOrNull(data.get("riskScore"));
        String riskLevel = text(data.get("riskLevel"));

        if (rate == null) {
            StringBuilder empty = new StringBuilder("近 ").append(days).append(" 天没有可判定的服药结果（应服 ")
                    .append(due).append(" 剂）");
            if (riskScore != null) {
                empty.append("；风险分 ").append(riskScore)
                        .append(riskLevel.isBlank() ? "" : "（" + riskLevel + "）");
            }
            empty.append("。建议先确认老人这几天是否按时服药");
            return empty.toString();
        }
        StringBuilder text = new StringBuilder("近 ").append(days).append(" 天应服 ").append(due)
                .append(" 剂，已确认 ").append(confirmed).append(" 剂，依从率 ")
                .append(formatRate(rate)).append("%");
        if (missed > 0) {
            text.append("，漏服 ").append(missed).append(" 次");
        }
        if (riskScore != null) {
            text.append("；风险分 ").append(riskScore)
                    .append(riskLevel.isBlank() ? "" : "（" + riskLevel + "）");
        }
        text.append("。").append(missed > 0 ? "建议把漏服集中的那顿单独设提醒" : "保持当前提醒节奏即可");
        return text.toString();
    }

    /** 设备：逐台说在线与电量，并给一条处置建议 */
    private static String device(Map<String, Object> result, Map<String, Object> data) {
        List<Map<String, Object>> devices = rows(data.get("devices"));
        if (devices.isEmpty()) {
            return clean(result);
        }
        List<String> parts = new ArrayList<>();
        boolean offline = false;
        boolean lowBattery = false;
        for (Map<String, Object> device : devices) {
            String name = text(device.get("name"));
            boolean online = Boolean.TRUE.equals(device.get("online"));
            Integer battery = integerOrNull(device.get("battery"));
            parts.add((name.isBlank() ? "设备" : name) + (online ? "在线" : "离线")
                    + (battery == null ? "" : "、电量 " + battery + "%"));
            offline |= !online;
            lowBattery |= battery != null && battery < 20;
        }
        String advice = offline ? "建议先检查网络或让家属现场看一下"
                : lowBattery ? "建议尽快充电" : "使用状态正常";
        return String.join("；", parts) + "。" + advice;
    }

    /** 位置：先说现在在哪，再说外出与围栏 */
    private static String location(Map<String, Object> result, Map<String, Object> data) {
        String current = text(data.get("currentAddress"));
        Integer outMinutes = integerOrNull(data.get("outMinutes"));
        Object distance = data.get("distanceKm");
        boolean fence = Boolean.TRUE.equals(data.get("geofenceAlert"));
        if (current.isBlank() && outMinutes == null && distance == null) {
            return clean(result);
        }
        StringBuilder text = new StringBuilder(current.isBlank() ? "目前没有定位到具体地点" : "现在在 " + current);
        if (outMinutes != null && outMinutes > 0) {
            text.append("，今天外出约 ").append(outMinutes).append(" 分钟");
        }
        if (distance != null) {
            text.append("，今日移动 ").append(distance).append(" 公里");
        }
        text.append(fence ? "。注意：已越出电子围栏，建议立即联系老人" : "。在活动范围内");
        return text.toString();
    }

    /** 知识库：只讲最相关的一条，并提示遵医嘱 */
    private static String knowledge(Map<String, Object> result, Map<String, Object> data) {
        List<Map<String, Object>> hits = rows(data.get("hits"));
        if (hits.isEmpty()) {
            return clean(result);
        }
        Map<String, Object> first = hits.get(0);
        String title = text(first.get("title"));
        String content = text(first.get("content"));
        StringBuilder text = new StringBuilder();
        if (!title.isBlank()) {
            text.append("《").append(title).append("》");
        }
        text.append(clip(content, 90));
        if (text.length() == 0) {
            return clean(result);
        }
        // 出处与复核日期是家属判断"这话是谁说的、还新不新"的依据，模板答复也必须带上
        String source = text(first.get("source"));
        String reviewed = text(first.get("reviewedAt"));
        boolean stale = Boolean.TRUE.equals(first.get("stale"));
        if (!source.isBlank() || !reviewed.isBlank() || stale) {
            List<String> meta = new ArrayList<>();
            if (!source.isBlank()) {
                meta.add("来源：" + source);
            }
            if (!reviewed.isBlank()) {
                meta.add("复核：" + reviewed);
            }
            if (stale) {
                meta.add("内容较早，请核对最新指南");
            }
            text.append("（").append(String.join("，", meta)).append("）");
        }
        // 三级响应：模糊命中时先说明"不完全匹配"，避免用户把相关参考当成确定结论
        String prefix = "related".equals(text(data.get("tier")))
                ? "没有完全匹配，先给你相关参考：" : "";
        return prefix + text + "。以上为科普，具体请遵医嘱";
    }

    /** 去掉声明与句末标点，得到可直接拼进答复的正文 */
    private static String clean(Map<String, Object> result) {
        return trimPunctuation(AgentDisclaimer.strip(String.valueOf(result.get("summary"))));
    }

    private static String toolOf(Map<String, Object> result) {
        Object tool = result.get("tool");
        return tool == null ? "" : String.valueOf(tool);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(Map<String, Object> result) {
        Object data = result.get("data");
        return data instanceof Map<?, ?> map ? castMap(map) : Map.of();
    }

    private static Map<String, Object> castMap(Map<?, ?> map) {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        map.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    private static List<Map<String, Object>> rows(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                rows.add(castMap(map));
            }
        }
        return rows;
    }

    private static List<String> strings(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(Objects::nonNull).map(String::valueOf).toList();
    }

    private static String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw);
    }

    private static int integer(Object raw, int fallback) {
        Integer value = integerOrNull(raw);
        return value == null ? fallback : value;
    }

    private static Integer integerOrNull(Object raw) {
        if (raw instanceof Number number) {
            return number.intValue();
        }
        if (raw == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Double decimal(Object raw) {
        if (raw instanceof Number number) {
            return number.doubleValue();
        }
        if (raw == null) {
            return null;
        }
        try {
            return Double.parseDouble(String.valueOf(raw).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /** 依从率保留一位小数，整数不显示 ".0" */
    private static String formatRate(double rate) {
        double rounded = Math.round(rate * 10) / 10.0;
        return rounded == Math.rint(rounded) ? String.valueOf((long) rounded) : String.valueOf(rounded);
    }

    private static void appendSentence(StringBuilder body, String sentence) {
        if (sentence == null || sentence.isBlank()) {
            return;
        }
        if (body.length() > 0) {
            body.append('。');
        }
        body.append(sentence);
    }

    private static String trimPunctuation(String text) {
        String value = text == null ? "" : text.strip();
        while (!value.isEmpty() && "。；，、,;.".indexOf(value.charAt(value.length() - 1)) >= 0) {
            value = value.substring(0, value.length() - 1).strip();
        }
        return value;
    }

    /** 超过上限时在最近的句子边界截断，避免把数字或药名切成半截 */
    private static String trim(String text) {
        if (text.length() <= MAX_LENGTH) {
            return text;
        }
        int cut = text.lastIndexOf('。', MAX_LENGTH);
        if (cut <= 0) {
            cut = MAX_LENGTH;
        }
        String head = text.substring(0, cut);
        return head.endsWith("。") || head.endsWith("；") ? head : head + "。";
    }

    private static String clip(String text, int max) {
        String value = text.strip();
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }
}
