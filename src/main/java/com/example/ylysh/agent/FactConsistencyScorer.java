package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 答案事实一致性评分（离线）。
 * <p>
 * 与 {@link GroundingGuard} 的分工：
 * <ul>
 *   <li>GroundingGuard 是<b>生成时</b>的硬闸门，只检查"这个数字有没有在任何工具结果里出现过"，
 *       属于字符串匹配，挡的是凭空编造；</li>
 *   <li>本类是<b>离线</b>评分器，检查"这个数字有没有挂到正确的指标上"，
 *       能识别"依从率 82%"而实际是 61.5% 这种<b>张冠李戴</b>——数字在证据里存在，
 *       但归属错了，GroundingGuard 拦不住。</li>
 * </ul>
 * 口径全部可复现，不调用大模型，断网可跑：
 * <ol>
 *   <li><b>可溯源率</b> = 能对应到某个事实字段（或字面出现在事实里）的数字 / 参与评分的数字；</li>
 *   <li><b>引用覆盖率</b> = 能落到具体指标的数字 / 参与评分的数字；</li>
 *   <li><b>矛盾</b> = 数字附近的关键词指向某指标，但数值与该指标事实相差超过容差，直接判 fail。</li>
 * </ol>
 * 参与评分的数字：排除日期、时间、编号（&gt;5 位）与"近 7 天 / 30 分钟 / 78 岁"这类时长年龄，
 * 因为它们不是指标值，纳进来只会把覆盖率稀释成噪声。
 * <p>
 * 局限必须说清：这是<b>规则级</b>一致性，不理解语义，也不判断医学正确性。
 * 它只能证明"数字和数据对得上"，不能证明"结论对"。
 */
public final class FactConsistencyScorer {

    public static final String PASS = "pass";
    public static final String REVIEW = "review";
    public static final String FAIL = "fail";

    /** 指标关键词 → 事实字段 */
    private static final Map<String, String> METRIC_WORDS = new LinkedHashMap<>();

    static {
        METRIC_WORDS.put("依从率", "adherence");
        METRIC_WORDS.put("依从性", "adherence");
        METRIC_WORDS.put("漏服", "missed");
        METRIC_WORDS.put("应服", "due");
        METRIC_WORDS.put("已服", "confirmed");
        METRIC_WORDS.put("已确认", "confirmed");
        METRIC_WORDS.put("待确认", "pending");
        METRIC_WORDS.put("心率异常", "heartAlerts");
        METRIC_WORDS.put("跌倒", "falls");
        METRIC_WORDS.put("工单", "orders");
    }

    /** 数字后面跟这些单位时视为上下文（时长/年龄/剂量），不参与指标比对 */
    private static final Set<String> CONTEXT_UNITS = Set.of(
            "天", "日", "小时", "分钟", "岁", "年", "月", "周", "片", "粒", "袋", "ml", "mg", "g");

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");
    private static final Pattern TIME_LIKE = Pattern.compile("\\d{1,2}:\\d{2}");
    private static final Pattern DATE_LIKE = Pattern.compile("\\d{4}-\\d{1,2}-\\d{1,2}");
    private static final Pattern CLAUSE = Pattern.compile("[。；;\\n]");

    /** 指标关键词必须出现在数字前方这么多个字符内，才算"这句在说这个指标" */
    private static final int PREFIX_WINDOW = 10;

    /** 允许关键词紧跟数字之后（如"61.5% 的依从率"） */
    private static final int SUFFIX_WINDOW = 6;

    private FactConsistencyScorer() {
    }

    /** 一处数值与事实冲突 */
    public record Contradiction(String metric, double expected, double actual, String clause) {
    }

    /**
     * 单条答案的评分报告。
     *
     * @param verdict        pass / review / fail
     * @param reasons        人话原因，直接展示
     * @param contradictions 数值与事实冲突的明细
     * @param numbers        参与评分的数字个数
     * @param traceable      能落到事实（含字面出现）的数字个数
     * @param cited          能落到具体指标字段的数字个数
     * @param unbound        既无指标归属、也不在事实中出现的数字
     */
    public record Report(String verdict, List<String> reasons, List<Contradiction> contradictions,
                         int numbers, int traceable, int cited, List<String> unbound) {

        public double traceRate() {
            return numbers == 0 ? 1.0 : round(traceable * 1.0 / numbers);
        }

        public double citationCoverage() {
            return numbers == 0 ? 1.0 : round(cited * 1.0 / numbers);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("verdict", verdict);
            data.put("traceRate", traceRate());
            data.put("citationCoverage", citationCoverage());
            data.put("numbers", numbers);
            data.put("traceable", traceable);
            data.put("cited", cited);
            data.put("contradictions", contradictions.stream().map(item -> {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("metric", item.metric());
                one.put("expected", item.expected());
                one.put("actual", item.actual());
                one.put("clause", item.clause());
                return one;
            }).toList());
            data.put("reasons", reasons);
            data.put("unbound", unbound);
            return data;
        }
    }

    /**
     * 对一条答案打分。
     *
     * @param answer 智能体生成的答复
     * @param facts  本轮工具/知识库提供的结构化事实，键为指标名（adherence/missed/due/...）
     */
    public static Report score(String answer, Map<String, Object> facts) {
        Map<String, Object> safeFacts = facts == null ? Map.of() : facts;
        List<Contradiction> contradictions = new ArrayList<>();
        List<String> unbound = new ArrayList<>();
        int numbers = 0;
        int traceable = 0;
        int cited = 0;

        for (String raw : CLAUSE.split(answer == null ? "" : answer)) {
            String clause = raw.trim();
            if (clause.isEmpty()) {
                continue;
            }
            // 日期与时间先抹掉，避免 2026-11-14 里的 2026 被当成指标值
            String cleaned = DATE_LIKE.matcher(TIME_LIKE.matcher(clause).replaceAll("")).replaceAll("");
            Matcher matcher = NUMBER.matcher(cleaned);
            while (matcher.find()) {
                String token = matcher.group();
                if (token.length() > 5) {
                    continue;
                }
                if (isContext(cleaned, matcher.end())) {
                    continue;
                }
                numbers++;
                double value = Double.parseDouble(token);
                String metric = nearestMetric(cleaned, matcher.start(), matcher.end());
                if (metric != null && safeFacts.containsKey(metric)) {
                    cited++;
                    traceable++;
                    double expected = toDouble(safeFacts.get(metric));
                    // 容差：整数口径允许 ±0.6（四舍五入），大数值再放宽 1%
                    double tolerance = Math.max(0.6, Math.abs(expected) * 0.01);
                    if (Math.abs(value - expected) > tolerance) {
                        contradictions.add(new Contradiction(metric, expected, value, clause));
                    }
                } else if (literalIn(value, safeFacts)) {
                    traceable++;
                } else if (!unbound.contains(token)) {
                    unbound.add(token);
                }
            }
        }

        List<String> reasons = new ArrayList<>();
        String verdict;
        if (!contradictions.isEmpty()) {
            verdict = FAIL;
            Contradiction first = contradictions.get(0);
            reasons.add("数值与事实不一致：" + first.metric() + " 应为 " + trimNumber(first.expected())
                    + "，答案写的是 " + trimNumber(first.actual()));
            if (contradictions.size() > 1) {
                reasons.add("另有 " + (contradictions.size() - 1) + " 处同类冲突");
            }
        } else if (numbers > 0 && traceRate(numbers, traceable) < 0.8) {
            verdict = REVIEW;
            reasons.add("有 " + (numbers - traceable) + " 个数字无法对应到任何事实字段，需要人工复核");
        } else if (numbers > 0 && citation(numbers, cited) < 0.6) {
            verdict = REVIEW;
            reasons.add("带数字的结论多数没有落到具体指标（引用覆盖率 "
                    + Math.round(cited * 100.0 / numbers) + "%），读者无法判断数字归属");
        } else {
            verdict = PASS;
            reasons.add("答案中的 " + numbers + " 个数字均可对应到事实字段，且无冲突");
        }
        return new Report(verdict, reasons, contradictions, numbers, traceable, cited, unbound);
    }

    /**
     * 一组标注用例的汇总指标。门槛按"宁可多复核，不可漏放"设置：
     * 错答判通过（漏判）必须为 0，正确答被判失败（误判）允许少量。
     *
     * @param cases 每条至少含 id、answer、facts、expected
     */
    public static Map<String, Object> evaluate(List<Map<String, Object>> cases) {
        int passed = 0;
        int missed = 0;
        int falseAlarm = 0;
        int expectedFail = 0;
        int expectedPass = 0;
        double traceSum = 0;
        double citationSum = 0;
        // 可溯源率只按"期望通过"的用例统计：标注集里 fail/review 用例本身就故意放了
        // 无法归属的数字，把它们算进平均只会让指标看起来更差，失去解释力
        double traceSumPass = 0;
        double citationSumPass = 0;
        int passCount = 0;
        List<Map<String, Object>> failures = new ArrayList<>();

        for (Map<String, Object> one : cases) {
            String answer = String.valueOf(one.getOrDefault("answer", ""));
            @SuppressWarnings("unchecked")
            Map<String, Object> facts = one.get("facts") instanceof Map<?, ?> map
                    ? (Map<String, Object>) map : Map.of();
            String expected = String.valueOf(one.getOrDefault("expected", PASS));
            Report report = score(answer, facts);
            traceSum += report.traceRate();
            citationSum += report.citationCoverage();

            if (report.verdict().equals(expected)) {
                passed++;
            } else {
                Map<String, Object> failure = new LinkedHashMap<>();
                failure.put("id", one.get("id"));
                failure.put("expected", expected);
                failure.put("actual", report.verdict());
                failure.put("reasons", report.reasons());
                failures.add(failure);
                if (FAIL.equals(expected)) {
                    missed++;
                } else if (PASS.equals(expected)) {
                    falseAlarm++;
                }
            }
            if (FAIL.equals(expected)) {
                expectedFail++;
            } else {
                expectedPass++;
            }
            if (PASS.equals(expected)) {
                traceSumPass += report.traceRate();
                citationSumPass += report.citationCoverage();
                passCount++;
            }
        }

        int total = cases.size();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", total);
        data.put("passed", passed);
        data.put("passRate", total == 0 ? 1.0 : round(passed * 1.0 / total));
        data.put("missRate", expectedFail == 0 ? 0.0 : round(missed * 1.0 / expectedFail));
        data.put("falseAlarmRate", expectedPass == 0 ? 0.0 : round(falseAlarm * 1.0 / expectedPass));
        data.put("avgTraceRate", passCount == 0 ? 1.0 : round(traceSumPass / passCount));
        data.put("avgCitationCoverage", passCount == 0 ? 1.0 : round(citationSumPass / passCount));
        data.put("avgTraceRateAll", total == 0 ? 1.0 : round(traceSum / total));
        data.put("avgCitationCoverageAll", total == 0 ? 1.0 : round(citationSum / total));
        data.put("failures", failures);
        return data;
    }

    /**
     * 数字后紧跟时长/年龄/剂量单位时视为上下文。
     * <p>
     * 必须跨过空白再判断：中文答复里常写成"近 7 天""提前 10 分钟"，
     * 数字与单位之间有空格，只看紧邻字符会把天数当成指标值，进而误判为矛盾。
     */
    private static boolean isContext(String text, int numberEnd) {
        int index = numberEnd;
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
            index++;
        }
        for (String unit : CONTEXT_UNITS) {
            if (text.startsWith(unit, index)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 找数字最近的指标关键词：优先看前 {{@value #PREFIX_WINDOW}} 个字符内、离数字最近的一个；
     * 前面没有再看紧跟其后的短后缀（"61.5% 的依从率"）。
     */
    private static String nearestMetric(String text, int numberStart, int numberEnd) {
        String best = null;
        int bestPos = -1;
        int from = Math.max(0, numberStart - PREFIX_WINDOW);
        String prefix = text.substring(from, numberStart);
        for (Map.Entry<String, String> entry : METRIC_WORDS.entrySet()) {
            int pos = prefix.lastIndexOf(entry.getKey());
            if (pos < 0) {
                continue;
            }
            // 关键词越长越优先，同长度取更靠近数字的
            if (best == null || entry.getKey().length() > best.length()
                    || (entry.getKey().length() == best.length() && pos > bestPos)) {
                best = entry.getKey();
                bestPos = pos;
            }
        }
        if (best != null) {
            return METRIC_WORDS.get(best);
        }
        int suffixEnd = Math.min(text.length(), numberEnd + SUFFIX_WINDOW);
        String suffix = text.substring(numberEnd, suffixEnd);
        for (Map.Entry<String, String> entry : METRIC_WORDS.entrySet()) {
            if (suffix.contains(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static boolean literalIn(double value, Map<String, Object> facts) {
        String token = trimNumber(value);
        for (Object fact : facts.values()) {
            if (fact == null) {
                continue;
            }
            if (trimNumber(toDouble(fact)).equals(token)) {
                return true;
            }
        }
        return false;
    }

    private static double toDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value).replace("%", "").trim());
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    private static String trimNumber(double value) {
        if (Double.isNaN(value)) {
            return "NaN";
        }
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.valueOf(Math.round(value * 10) / 10.0);
    }

    private static double traceRate(int numbers, int traceable) {
        return numbers == 0 ? 1.0 : traceable * 1.0 / numbers;
    }

    private static double citation(int numbers, int cited) {
        return numbers == 0 ? 1.0 : cited * 1.0 / numbers;
    }

    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }

    /** 供标注集做键名校验，避免写错字段名后静默失效 */
    public static Set<String> metricKeys() {
        return new LinkedHashSet<>(METRIC_WORDS.values());
    }
}
