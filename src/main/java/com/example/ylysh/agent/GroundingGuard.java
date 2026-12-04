package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 数字事实校验：回答里出现的每个数字，必须能在本轮工具返回的数据里找到依据，
 * 且当工具声明了<b>事实槽位</b>时，数字还必须挂对指标。
 * <p>
 * 这是"防编造"的硬闸门：模型可能把 {@code 82%} 写成 {@code 85%}，也可能凭空补一个
 * "预计漏服 2 次"。此前系统只在反馈统计里做**事后**字符串匹配，不拦截；
 * 现在前移到生成之后：校验不通过先重写一次，仍不通过就退回模板答复。
 * <p>
 * 两档口径：
 * <ul>
 *   <li><b>存在性</b>（老口径，兜底）：数字 token 是否出现在工具结果文本中。</li>
 *   <li><b>归属</b>（新口径）：若答复在该数字附近说了某个指标名，则该指标的值必须等于这个数字。
 *       这拦的是"串位"——工具里依从率 82、风险分 65，答复写"依从率 65%"，
 *       数字确实在结果里出现过，但挂在了错的指标上。</li>
 * </ul>
 * 校验仍是近似的：只看数字与标签的邻近关系，不做语义理解，因此拦截率不等于准确率——
 * 这一点必须如实标注，不能把它说成事实一致性评测。
 */
public final class GroundingGuard {

    /** 匹配百分比、次数、时间里的数字 token */
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");

    /** 超过该位数的数字视为编号/长数值，不参与校验，避免误伤 */
    private static final int IGNORE_LONGER_THAN = 5;

    /**
     * 归属判定时向数字两侧看的字数。
     * <p>
     * 答复整体被限制在 120 字以内，一句话里"指标名 + 数值"通常相邻；
     * 取 14 字是因为模板句会出现「近 14 天应服 12 剂，已确认 10 剂，依从率 83%」这种
     * 同一句里多个指标连着报的写法，窗口太小会把后面的数字误挂到前面的指标上。
     */
    private static final int ATTRIBUTION_WINDOW = 14;

    private GroundingGuard() {
    }

    /**
     * 校验结果。
     *
     * @param grounded       是否全部数字都有依据且归属正确
     * @param checked        抽取到的数字 token 数
     * @param ungrounded     找不到依据的数字（去重、保序）
     * @param misattributed  挂错指标的数字，形如 {@code 65→依从率}
     * @param attributed     成功核对归属的数字个数
     * @param evidenceLength 校验所用证据长度，便于排查
     */
    public record Check(boolean grounded, int checked, List<String> ungrounded,
                        List<String> misattributed, int attributed, int evidenceLength) {

        /** 兼容老调用方：没有归属校验结果时按"只查存在性"构造 */
        public Check(boolean grounded, int checked, List<String> ungrounded, int evidenceLength) {
            this(grounded, checked, ungrounded, List.of(), 0, evidenceLength);
        }

        public double groundedRate() {
            if (checked == 0) {
                return 1.0;
            }
            int bad = Math.min(ungrounded.size() + misattributed.size(), checked);
            return Math.round((checked - bad) * 1000.0 / checked) / 10.0;
        }

        public String text() {
            if (grounded) {
                if (attributed > 0) {
                    return "回答中的 " + checked + " 个数字均可在工具返回中找到依据，其中 "
                            + attributed + " 个已核对指标归属";
                }
                return "回答中的 " + checked + " 个数字均可在工具返回中找到依据";
            }
            List<String> parts = new ArrayList<>();
            if (!ungrounded.isEmpty()) {
                parts.add("缺少工具依据：" + String.join("、", ungrounded));
            }
            if (!misattributed.isEmpty()) {
                parts.add("指标归属不一致：" + String.join("、", misattributed));
            }
            return "回答中有数字未通过校验（" + String.join("；", parts) + "）";
        }
    }

    /**
     * @param reply   模型生成的答复
     * @param results 本轮工具返回结果
     */
    public static Check check(String reply, Collection<Map<String, Object>> results) {
        String evidence = evidenceOf(results);
        if (reply == null || reply.isBlank()) {
            return new Check(true, 0, List.of(), List.of(), 0, evidence.length());
        }
        List<AgentFact> facts = AgentFacts.collect(results);
        // 证据侧同样按「数字 token」切分再比对。用子串包含会让 0~9 的单个数字永远命中
        // （证据里任何 "12" 都包含 "1"），等于对最常见的一位数报数完全失效。
        Set<String> evidenceTokens = tokens(evidence);
        List<String> ungrounded = new ArrayList<>();
        List<String> misattributed = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int checked = 0;
        int attributed = 0;

        Matcher matcher = NUMBER.matcher(reply);
        while (matcher.find()) {
            String token = matcher.group().replace(",", "");
            if (token.length() > IGNORE_LONGER_THAN || isYear(token)) {
                continue;
            }
            // 同一数字重复出现只校验首次：第二次几乎总是同一句里的复述，
            // 重复报错会把整句话刷成一片，反而看不清真正出问题的那处
            if (!seen.add(token)) {
                continue;
            }
            checked++;
            if (facts.isEmpty()) {
                if (!evidenceTokens.contains(token)) {
                    ungrounded.add(token);
                }
                continue;
            }
            // "近 7 天依从率 65%" 里的 7 是时间表达，不是任何指标的取值：
            // 若照常做归属判定，它会被判成"7 挂到了依从率上"，把正确答复也拦下来
            String claimed = followedByTimeUnit(reply, matcher.end())
                    ? null : nearbyMetric(reply, matcher.start(), matcher.end(), facts);
            if (claimed != null) {
                boolean consistent = facts.stream()
                        .anyMatch(fact -> claimed.equals(fact.metric()) && fact.matches(token));
                if (consistent) {
                    attributed++;
                } else {
                    misattributed.add(token + "→" + labelOf(claimed, facts));
                }
                continue;
            }
            boolean valueHit = facts.stream().anyMatch(fact -> fact.matches(token));
            if (valueHit) {
                // 数字能对上某个槽位，只是答复没点指标名：不算串位，也不强求补标签
                attributed++;
            } else if (!evidenceTokens.contains(token)) {
                ungrounded.add(token);
            }
        }
        boolean grounded = ungrounded.isEmpty() && misattributed.isEmpty();
        return new Check(grounded, checked, ungrounded, misattributed, attributed, evidence.length());
    }

    /**
     * 找出答复里与这个数字最靠近的指标名。
     * <p>
     * 距离优先、同距离取更长标签：「疑似漏服 2 次、严重漏服 1 次」里，
     * "漏服"这种被两个指标共用的词必须让位给完整的「严重漏服」，否则 2 次会被挂到严重漏服上。
     *
     * @return 指标键；数字附近没有任何指标名时返回 null
     */
    private static String nearbyMetric(String reply, int start, int end, List<AgentFact> facts) {
        int from = Math.max(0, start - ATTRIBUTION_WINDOW);
        int to = Math.min(reply.length(), end + ATTRIBUTION_WINDOW);
        String window = reply.substring(from, to);
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        int bestLength = 0;
        for (AgentFact fact : facts) {
            for (String name : fact.names()) {
                // 单字标签太容易在任何句子里误命中（"天""次""分"），一律不参与
                if (name == null || name.length() < 2) {
                    continue;
                }
                int index = window.indexOf(name);
                while (index >= 0) {
                    int center = from + index + name.length() / 2;
                    int distance = Math.abs(center - start);
                    if (distance < bestDistance
                            || (distance == bestDistance && name.length() > bestLength)) {
                        bestDistance = distance;
                        bestLength = name.length();
                        best = fact.metric();
                    }
                    index = window.indexOf(name, index + 1);
                }
            }
        }
        return best;
    }

    /** 单字时间量词：紧跟这些字的数字按时间表达处理，不参与指标归属判定 */
    private static final Set<String> TIME_UNITS = Set.of("天", "日", "周", "月", "年", "岁", "点", "号", "秒", "时");

    /** 双字时间量词 */
    private static final List<String> TIME_UNIT_WORDS = List.of("小时", "分钟", "个月");

    /**
     * 数字后面是否跟着时间量词。
     * <p>
     * 刻意不含"分"：风险分的单位就是"分"，把"65 分"当成时间会把最该校验的那类数字放过去。
     * 时间里的"分钟"用双字判断兜住。
     */
    private static boolean followedByTimeUnit(String reply, int end) {
        int index = end;
        while (index < reply.length() && Character.isWhitespace(reply.charAt(index))) {
            index++;
        }
        if (index >= reply.length()) {
            return false;
        }
        if (TIME_UNITS.contains(String.valueOf(reply.charAt(index)))) {
            return true;
        }
        for (String word : TIME_UNIT_WORDS) {
            if (reply.startsWith(word, index)) {
                return true;
            }
        }
        return false;
    }

    private static String labelOf(String metric, List<AgentFact> facts) {
        for (AgentFact fact : facts) {
            if (metric.equals(fact.metric()) && fact.label() != null && !fact.label().isBlank()) {
                return fact.label();
            }
        }
        return metric;
    }

    /** 19xx / 20xx 视为年份，不作为"编造数据"的证据 */
    private static boolean isYear(String token) {
        return token.length() == 4 && (token.startsWith("19") || token.startsWith("20"));
    }

    /**
     * 把工具结果拼成证据文本：去掉 JSON 结构符号与千分位，便于做包含判断。
     */
    public static String evidenceOf(Collection<Map<String, Object>> results) {
        if (results == null || results.isEmpty()) {
            return "";
        }
        StringBuilder evidence = new StringBuilder();
        for (Map<String, Object> result : results) {
            for (Map.Entry<String, Object> entry : result.entrySet()) {
                if (entry.getValue() != null) {
                    evidence.append(entry.getValue()).append(' ');
                }
            }
        }
        return evidence.toString();
    }

    /** 抽取数字 token：去掉百分号、单位后再比较，避免"82%"与"82"判为不同 */
    private static Set<String> tokens(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        Matcher matcher = NUMBER.matcher(text);
        while (matcher.find()) {
            String token = matcher.group();
            // "1,200" 这类千分位先去掉逗号
            tokens.add(token.replace(",", ""));
            if (token.endsWith(".0")) {
                tokens.add(token.substring(0, token.length() - 2));
            }
        }
        return tokens;
    }
}
