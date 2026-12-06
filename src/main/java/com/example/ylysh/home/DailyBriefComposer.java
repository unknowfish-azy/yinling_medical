package com.example.ylysh.home;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 首页「每日照护小结」的纯逻辑文案组装。
 * <p>
 * 四条硬边界（和 {@code ProactiveDialogComposer} 同一条约定）：
 * <ol>
 *   <li><b>不调大模型</b>：只做模板拼接，句子但凡让模型改一个数字就会对不上台账；</li>
 *   <li><b>数字只有一个出处</b>：全从传入的 facts 取，facts 由调用方从
 *       {@code RiskScoringService} / {@code MedicationMetrics} / {@code DoseLedger} 装好，
 *       这里不自己算、不自己猜；</li>
 *   <li><b>窗口必须说清</b>：{@code due/confirmed/known/adherence} 是<b>昨天</b>口径，
 *       {@code risk/alerts} 是<b>近 14 天</b>口径，句子里必须写明窗口，
 *       不能把 14 天依从率说成「昨天的依从率」；</li>
 *   <li><b>没有数据就说没有</b>：依从率 {@code -1} 表示无证据（{@code MedicationMetrics} 约定），
 *       既不报「0%」也不报「-1%」，跟 {@code AdherenceNarrative} 一个口径。</li>
 * </ol>
 */
public final class DailyBriefComposer {

    private DailyBriefComposer() {
    }

    /**
     * @param facts due/confirmed/known/missed/adherence/yesterdayLabel/elderName/elderCount
     *              /risk/riskLevel/alerts/windowDays/expectedMissed/weakDrugs
     * @return 三段式小结：昨日照护 → 今日重点 → 需要注意
     */
    public static Map<String, Object> compose(Map<String, Object> facts) {
        Map<String, Object> safe = facts == null ? Map.of() : facts;
        int due = number(safe.get("due"));
        int confirmed = number(safe.get("confirmed"));
        int known = number(safe.get("known"));
        int missed = number(safe.get("missed"));
        Double adherence = rateOrNullDouble(safe.get("adherence"));
        Integer risk = rateOrNull(safe.get("risk"));
        String riskLevel = text(safe.get("riskLevel"));
        String elderName = text(safe.get("elderName"));
        int elderCount = number(safe.get("elderCount"));
        int alerts = number(safe.get("alerts"));
        int windowDays = number(safe.get("windowDays")) > 0 ? number(safe.get("windowDays")) : 14;
        // 预测是「次」的小数（如 0.7 次/24 小时）：直接截断会变成 0 次，
        // 于是页面说「暂无漏服预测」，而模型其实预测有一次风险。四舍五入更贴近口径。
        int expectedMissed = roundedNumber(safe.get("expectedMissed"));
        String day = text(safe.get("yesterdayLabel"));
        if (day.isEmpty()) {
            day = "昨天";
        }
        @SuppressWarnings("unchecked")
        List<String> weakDrugs = safe.get("weakDrugs") instanceof List<?> list
                ? list.stream().map(String::valueOf).filter(s -> !s.isBlank()).toList() : List.of();

        // 双保险：即便调用方传了 0%，只要一个已知结果都没有，就不宣称依从率可用
        boolean rateAvailable = adherence != null && known > 0;

        // 第一段：昨日照护。没有绑定老人 / 没有记录 / 有记录但没结果，三种情况分开说
        String yesterday;
        if (elderCount == 0) {
            yesterday = "还没有绑定照看的老人，添加后这里会显示每天的服药小结。";
        } else if (due == 0 && known == 0) {
            yesterday = day + "没有需要确认的服药安排，也没有收到服药记录。";
        } else if (known == 0) {
            yesterday = day + "应服 " + due + " 剂，目前还没有收到确认或漏服记录；"
                    + "没有结果就不算依从率，不是 0%。";
        } else if (due == 0) {
            // 计划已删但历史记录还在：应服 0 剂却有一条确认，不能写成「应服 0 剂、依从率 100%」
            yesterday = day + "的计划里没有需要服的药，但收到 " + known + " 条服药记录（已确认 "
                    + confirmed + " 剂）。";
        } else {
            String rateText = rateAvailable
                    ? "当日依从率 " + formatRate(adherence) + "%" : "当日依从率暂不可用";
            // 「已确认 4 剂（其中 2 剂漏服）」会被读成「4 剂里有 2 剂漏服」，
            // 漏服与已确认是并列关系，必须分开说
            String missedText = missed > 0 ? "、漏服 " + missed + " 剂" : "";
            yesterday = day + "应服 " + due + " 剂，已确认 " + confirmed + " 剂" + missedText
                    + "，" + rateText + "。";
        }

        // 第二段：今日重点。风险分是 14 天口径，必须带上对象；预测是未来 24 小时
        String today;
        if (elderCount == 0) {
            // 没有绑定老人时说「风险分还没算出来」会让人以为系统在算，实际是无对象可算
            today = "绑定老人后，这里会按近 " + windowDays + " 天风险分和漏服预测给出今天的重点。";
        } else {
            List<String> focus = new ArrayList<>();
            String who = elderName.isEmpty() ? "老人" : elderName;
            if (risk != null) {
                focus.add(who + "近 " + windowDays + " 天风险分 " + risk
                        + (riskLevel.isEmpty() ? "" : "（" + riskLevel + "）"));
            } else {
                focus.add("风险分还没有算出来，先不判断是否安全");
            }
            if (expectedMissed > 0) {
                focus.add("未来 24 小时预计漏服 " + expectedMissed + " 次");
            } else if (safe.get("forecast") instanceof Map<?, ?> f && !f.isEmpty()) {
                focus.add("未来 24 小时暂无漏服预测");
            }
            if (!weakDrugs.isEmpty()) {
                focus.add("优先复习" + String.join("、", weakDrugs.subList(0, Math.min(2, weakDrugs.size()))));
            }
            today = String.join("；", focus) + "。";
        }

        // 第三段：需要注意。预警条数与「异常预警」页同一范围（全部时间、所有绑定老人），
        // 所以这里不写「近 N 天」；风险分才带 14 天窗口。两句话的窗口不能混。
        String attention;
        if (elderCount == 0) {
            attention = "还没有可以统计的照护记录。";
        } else if (alerts == 0) {
            // 没有预警记录时也不能一概说「没事」：高风险分或昨日漏服都要如实提示
            if (risk != null && risk >= 60) {
                attention = "近 " + windowDays + " 天风险分 " + risk
                        + "，处于高风险区间，建议今天重点核对服药情况。";
            } else if (missed > 0) {
                attention = day + "有 " + missed + " 剂漏服，建议先确认老人今天的服药安排。";
            } else if (expectedMissed > 0) {
                attention = "未来 24 小时预计漏服 " + expectedMissed + " 次，建议提前提醒老人。";
            } else {
                attention = "暂时没有需要关注的异常记录。";
            }
        } else {
            attention = "有 " + alerts + " 条需关注的记录，建议看看具体说了什么。";
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("yesterday", yesterday);
        result.put("today", today);
        result.put("attention", attention);
        result.put("text", yesterday + "\n" + today + "\n" + attention);
        // 把用到的数字原样带回去，前端可对账；缺的证据也标出来，别让人以为算过了
        Map<String, Object> echoes = new LinkedHashMap<>(safe);
        echoes.put("rateAvailable", rateAvailable);
        echoes.put("riskAvailable", risk != null);
        result.put("facts", echoes);
        return result;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static int number(Object value) {
        Integer n = numberOrNull(value);
        return n == null ? 0 : n;
    }

    /** 可能是小数的计数（预测次数）：四舍五入，不能像整数那样直接截断 */
    private static int roundedNumber(Object value) {
        if (value instanceof Number n) {
            return (int) Math.round(n.doubleValue());
        }
        if (value instanceof String s && !s.isBlank()) {
            try {
                return (int) Math.round(Double.parseDouble(s.trim()));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static Integer numberOrNull(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s && !s.isBlank()) {
            try {
                return Integer.valueOf(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /** 依从率/风险分：-1 与负数都表示「无证据」，不能当成一个有效数字说出口 */
    private static Integer rateOrNull(Object value) {
        Integer n = numberOrNull(value);
        return n == null || n < 0 ? null : n;
    }

    /** 依从率保留 Snapshot 的一位小数；整数不显示多余的 .0 */
    private static Double rateOrNullDouble(Object value) {
        if (!(value instanceof Number n) || n.doubleValue() < 0) {
            return null;
        }
        return n.doubleValue();
    }

    private static String formatRate(double value) {
        return value == Math.rint(value)
                ? String.valueOf((int) value)
                : String.valueOf(value);
    }
}
