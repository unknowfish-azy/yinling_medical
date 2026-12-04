package com.example.ylysh.agent;

import java.time.LocalDate;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从自然语言问题里抽取统计窗口与目标日期。
 * <p>
 * 独立成类便于单测：这些参数一旦解析错，工具取的就是错的数据，
 * 答案里的数字再"整齐"也是错的。典型例子是把"上周三去哪了"当成今天，
 * 或者把"月报"当成近 7 天。
 * <p>
 * 口径说明：
 * <ul>
 *   <li>{@link #days} 返回"最近 N 天"的窗口长度，含今天；无法判断时返回 null，
 *       由工具用自身默认值，避免把"今天"错算成 14 天</li>
 *   <li>{@link #date} 返回 yyyy-MM-dd；无法判断时返回 null，由工具默认今天</li>
 *   <li>"上个月"按近 30 天近似，不做自然月边界计算（工具只支持窗口，不支持区间）</li>
 * </ul>
 */
public final class AgentTimeParser {

    private static final Map<String, Integer> CN_NUMBERS = Map.ofEntries(
            Map.entry("一", 1), Map.entry("两", 2), Map.entry("二", 2), Map.entry("三", 3),
            Map.entry("四", 4), Map.entry("五", 5), Map.entry("六", 6), Map.entry("七", 7),
            Map.entry("八", 8), Map.entry("九", 9), Map.entry("十", 10), Map.entry("十四", 14),
            Map.entry("二十", 20), Map.entry("三十", 30));

    private static final Pattern DAYS_PATTERN =
            Pattern.compile("(\\d{1,2}|十四|二十|三十|[一两二三四五六七八九十])天");

    private static final Pattern WEEK_PATTERN =
            Pattern.compile("(\\d{1,2}|[一两二三四])?(?:个)?(?:周|星期)");

    private static final Pattern MONTH_DAY =
            Pattern.compile("(\\d{1,2})月(\\d{1,2})[日号]");

    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{1,2}-\\d{1,2}");

    /** 星期表达："上周三""这周五""星期三"；1=周一 … 7=周日 */
    private static final Pattern WEEKDAY =
            Pattern.compile("(上|这|本|下)?(?:个)?(?:周|星期|礼拜)([一二三四五六日天1-7])");

    private static final Map<String, Integer> WEEKDAY_INDEX = Map.ofEntries(
            Map.entry("一", 1), Map.entry("二", 2), Map.entry("三", 3), Map.entry("四", 4),
            Map.entry("五", 5), Map.entry("六", 6), Map.entry("日", 7), Map.entry("天", 7),
            Map.entry("1", 1), Map.entry("2", 2), Map.entry("3", 3), Map.entry("4", 4),
            Map.entry("5", 5), Map.entry("6", 6), Map.entry("7", 7));

    private AgentTimeParser() {
    }

    /** 统计窗口天数；无法判断返回 null */
    public static Integer days(String question) {
        String text = normalize(question);
        if (text.isEmpty()) {
            return null;
        }
        if (text.contains("今天") || text.contains("今日") || text.contains("这顿")) {
            return 1;
        }
        // "大前天"含"前天"，必须先判；"前天"要 3 天窗口才覆盖得到
        if (text.contains("大前天")) {
            return 4;
        }
        if (text.contains("前天")) {
            return 3;
        }
        if (text.contains("昨天") || text.contains("昨日")) {
            return 2;
        }
        Matcher dayMatch = DAYS_PATTERN.matcher(text);
        if (dayMatch.find()) {
            Integer value = parseNumber(dayMatch.group(1));
            if (value != null && value >= 1 && value <= 90) {
                return value;
            }
        }
        if (text.contains("一个月") || text.contains("上个月") || text.contains("近一个月")
                || text.contains("三十天") || text.contains("月报") || text.contains("月度")) {
            return 30;
        }
        if (text.contains("两周") || text.contains("半个月")) {
            return 14;
        }
        if (text.contains("这周") || text.contains("本周") || text.contains("一周")
                || text.contains("近7天") || text.contains("近七天")) {
            return 7;
        }
        Matcher weekMatch = WEEK_PATTERN.matcher(text);
        if (weekMatch.find() && weekMatch.group(1) != null) {
            Integer value = parseNumber(weekMatch.group(1));
            if (value != null && value >= 1 && value <= 12) {
                return value * 7;
            }
        }
        return null;
    }

    /** 目标日期 yyyy-MM-dd；无法判断返回 null（由工具默认今天） */
    public static String date(String question) {
        String text = normalize(question);
        if (text.isEmpty()) {
            return null;
        }
        if (text.contains("大前天")) {
            return LocalDate.now().minusDays(3).toString();
        }
        if (text.contains("前天")) {
            return LocalDate.now().minusDays(2).toString();
        }
        if (text.contains("昨天") || text.contains("昨日")) {
            return LocalDate.now().minusDays(1).toString();
        }
        Matcher iso = ISO_DATE.matcher(text);
        if (iso.find()) {
            return iso.group();
        }
        String weekday = weekdayDate(text);
        if (weekday != null) {
            return weekday;
        }
        Matcher monthDay = MONTH_DAY.matcher(text);
        if (monthDay.find()) {
            try {
                int month = Integer.parseInt(monthDay.group(1));
                int day = Integer.parseInt(monthDay.group(2));
                LocalDate date = LocalDate.of(LocalDate.now().getYear(), month, day);
                // 没说年份时，超过今天的日期按去年算，避免"12月20日"被解释成未来
                return date.isAfter(LocalDate.now()) ? date.minusYears(1).toString() : date.toString();
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * 面向排期/改期的日期：今天或未来。
     * <p>
     * {@link #date} 是「查历史」口径，裸"11月28日"会被理解为去年；
     * 改期、建任务这类场景必须按未来理解，否则确认后会把复诊改到过去。
     */
    public static String futureDate(String question) {
        String text = normalize(question);
        if (text.isEmpty()) {
            return null;
        }
        LocalDate today = LocalDate.now();
        if (text.contains("大后天")) {
            return today.plusDays(3).toString();
        }
        if (text.contains("后天")) {
            return today.plusDays(2).toString();
        }
        if (text.contains("明天") || text.contains("明日")) {
            return today.plusDays(1).toString();
        }
        if (text.contains("今天") || text.contains("今日")) {
            return today.toString();
        }
        Matcher iso = ISO_DATE.matcher(text);
        if (iso.find()) {
            try {
                return LocalDate.parse(iso.group()).toString();
            } catch (Exception ignored) {
                return null;
            }
        }
        String weekday = weekdayDate(text);
        if (weekday != null) {
            LocalDate date = LocalDate.parse(weekday);
            // 裸"周三"在历史口径里是最近一个过去的周三；排期场景要的是下一个周三
            if (date.isBefore(today)) {
                date = date.plusWeeks(1);
            }
            return date.toString();
        }
        Matcher monthDay = MONTH_DAY.matcher(text);
        if (monthDay.find()) {
            try {
                LocalDate date = LocalDate.of(today.getYear(),
                        Integer.parseInt(monthDay.group(1)), Integer.parseInt(monthDay.group(2)));
                return date.isBefore(today) ? date.plusYears(1).toString() : date.toString();
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * 星期表达换算成具体日期。
     * "周三"没说上周还是这周时，按最近一个已经过去的周三算；"下周三"才往后推。
     */
    private static String weekdayDate(String text) {
        Matcher matcher = WEEKDAY.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        Integer target = WEEKDAY_INDEX.get(matcher.group(2));
        if (target == null) {
            return null;
        }
        LocalDate today = LocalDate.now();
        LocalDate date = today.minusDays(today.getDayOfWeek().getValue() - target);
        String prefix = matcher.group(1);
        if ("上".equals(prefix)) {
            date = date.minusWeeks(1);
        } else if ("下".equals(prefix)) {
            date = date.plusWeeks(1);
        } else if (prefix == null && date.isAfter(today)) {
            // 裸"周三"指最近一个已经过去的周三；说"这周五"就是本周五，即使还没到
            date = date.minusWeeks(1);
        }
        return date.toString();
    }

    private static Integer parseNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return CN_NUMBERS.get(raw.trim());
        }
    }

    /** 去空白、全角转半角、统一小写，让"近 7 天""３天"都能落在同一套正则上 */
    private static String normalize(String question) {
        if (question == null) {
            return "";
        }
        String lower = question.toLowerCase(java.util.Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isWhitespace(c) || c == '\u3000') {
                continue;
            }
            if (c >= '！' && c <= '～') {
                c = (char) (c - 0xFEE0);
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
