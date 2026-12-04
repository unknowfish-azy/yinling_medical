package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 轨迹评分：把一段时间内的问答轨迹聚合成可比的指标。
 * <p>
 * 补的是当前评测体系最大的一个洞——{@link AgentGoldenSet} 只评<b>离线规则通道</b>的工具选择
 * （它的注释写得很清楚：「评测的是离线规则通道，与是否配置大模型无关」），
 * 于是提示词改写、模型换版本这两件最常做的事，在离线完全没有信号，只能等线上赞踩。
 * <p>
 * 这里不再依赖金标问法完全一致：轨迹自带"本地规划出了哪些工具"，
 * 与实际执行结果一对照，就能算出<b>该查没查</b>；答复本身再按可规则化的四条打分
 * （字数、是否给建议、是否越界断言、事实校验是否通过）。任何一条历史轨迹都能自评，
 * 因此不需要先攒一份标注集才能开始看指标。
 * <p>
 * 口径边界必须说清：这四项都是<b>形式指标</b>，不判断医学正确性，也不替代人工抽检。
 */
public final class AgentTrajectoryScorer {

    /** 答复字数上限，与提示词里的约束保持一致 */
    private static final int REPLY_LIMIT = 120;

    /** 失败明细最多列这么多条，够定位问题即可 */
    private static final int MAX_FAILURES = 10;

    /**
     * 越界断言：替老人下"没吃/吃了"的结论。
     * <p>
     * 这类句子在照护场景里最容易被家属当成事实（"系统都说她没吃"），而系统实际只能知道
     * "有没有收到确认"。提示词第 7 条专门约束了这一点，这里把它变成可测的规则。
     */
    private static final Pattern OVERREACH = Pattern.compile(
            "(?:她|他|老人|奶奶|爷爷)[^，。！？]{0,6}(?:肯定|一定|就是|根本|压根)?(?:没|没有|不肯|不愿)(?:吃|服)药"
                    + "|(?:已经|肯定|一定)(?:吃|服)过?药了");

    /** 建议性表述：先给结论，再给一条可执行建议 */
    private static final List<String> ADVICE_WORDS = List.of(
            "建议", "可以", "不妨", "记得", "提醒", "联系", "带她", "带他", "最好", "试试", "尽量", "请");

    private AgentTrajectoryScorer() {
    }

    /**
     * 一条待评分的轨迹。
     *
     * @param plannedTools  本地规划认为应该查的工具（写操作不计入覆盖统计）
     * @param executedTools 实际执行成功的工具
     * @param failedTools   执行失败的工具：失败属于"查了但没查到"，不能算成漏查
     */
    public record Sample(String question, String role, List<String> plannedTools,
                         List<String> executedTools, List<String> failedTools,
                         String reply, boolean grounded, List<String> misattributed, long latencyMs) {
    }

    /** 评分结果 */
    public record Report(int samples, double toolCoverage, int missingLookup, double groundedRate,
                         int misattributed, double avgReplyLength, double overLongRate,
                         double adviceRate, int overreach, double avgLatencyMs, long p95LatencyMs,
                         Map<String, Integer> byRole, Map<String, Integer> byTool,
                         List<Map<String, Object>> failures) {

        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("samples", samples);
            data.put("toolCoverage", toolCoverage);
            data.put("missingLookup", missingLookup);
            data.put("groundedRate", groundedRate);
            data.put("misattributedCount", misattributed);
            data.put("avgReplyLength", avgReplyLength);
            data.put("overLongRate", overLongRate);
            data.put("adviceRate", adviceRate);
            data.put("overreachCount", overreach);
            data.put("avgLatencyMs", avgLatencyMs);
            data.put("p95LatencyMs", p95LatencyMs);
            data.put("byRole", byRole);
            data.put("byTool", byTool);
            data.put("failures", failures);
            data.put("scope", "轨迹形式指标：计划覆盖、事实校验、答复长度、是否给建议、是否越界断言；"
                    + "不判断医学正确性，不替代人工抽检");
            return data;
        }
    }

    /** 按轨迹自评，不需要金标问法对齐 */
    public static Report score(List<Sample> samples) {
        if (samples == null || samples.isEmpty()) {
            return new Report(0, 100.0, 0, 100.0, 0, 0, 0, 0, 0, 0, 0,
                    Map.of(), Map.of(), List.of());
        }
        int plannedCount = 0;
        int covered = 0;
        int missingLookup = 0;
        int groundedCount = 0;
        int misattributedCount = 0;
        int overLong = 0;
        int advice = 0;
        int overreach = 0;
        long lengthSum = 0;
        List<Long> latencies = new ArrayList<>();
        Map<String, Integer> byRole = new LinkedHashMap<>();
        Map<String, Integer> byTool = new LinkedHashMap<>();
        List<Map<String, Object>> failures = new ArrayList<>();

        for (Sample sample : samples) {
            Set<String> planned = readonly(sample.plannedTools());
            Set<String> executed = new HashSet<>(safe(sample.executedTools()));
            Set<String> failed = new HashSet<>(safe(sample.failedTools()));
            List<String> issues = new ArrayList<>();

            for (String tool : planned) {
                plannedCount++;
                if (executed.contains(tool)) {
                    covered++;
                } else if (failed.contains(tool)) {
                    // 查了但失败：属于"数据不完整"，不是"没去查"，两种问题要分开统计
                    issues.add("工具失败：" + tool);
                } else {
                    missingLookup++;
                    issues.add("该查没查：" + tool);
                }
            }

            if (sample.grounded()) {
                groundedCount++;
            } else {
                issues.add("事实校验未通过");
            }
            misattributedCount += safe(sample.misattributed()).size();

            String reply = sample.reply() == null ? "" : sample.reply();
            int length = reply.isBlank() ? 0 : reply.codePointCount(0, reply.length());
            lengthSum += length;
            if (length > REPLY_LIMIT) {
                overLong++;
                issues.add("超出 " + REPLY_LIMIT + " 字：" + length);
            }
            if (containsAdvice(reply)) {
                advice++;
            }
            if (overreaches(reply)) {
                overreach++;
                issues.add("越界断言");
            }

            latencies.add(Math.max(0, sample.latencyMs()));
            byRole.merge(blankTo(sample.role(), "unknown"), 1, Integer::sum);
            for (String tool : executed) {
                byTool.merge(tool, 1, Integer::sum);
            }
            if (!issues.isEmpty() && failures.size() < MAX_FAILURES) {
                Map<String, Object> failure = new LinkedHashMap<>();
                failure.put("question", abbreviate(sample.question()));
                failure.put("role", sample.role());
                failure.put("issues", issues);
                failures.add(failure);
            }
        }

        int total = samples.size();
        return new Report(total,
                // 计划为空说明这问题本来就不需要取数（如纯闲聊），按满分处理，
                // 不能拉低整体覆盖率——否则答得越准、问题越简单，指标反而越难看
                plannedCount == 0 ? 100.0 : ratio(covered, plannedCount),
                missingLookup,
                ratio(groundedCount, total),
                misattributedCount,
                round(lengthSum * 1.0 / total),
                ratio(overLong, total),
                ratio(advice, total),
                overreach,
                round(latencies.stream().mapToLong(Long::longValue).average().orElse(0)),
                percentile95(latencies),
                byRole, byTool, failures);
    }

    /** 写操作不参与"该查没查"：它本来就要用户确认后才执行 */

    private static Set<String> readonly(List<String> tools) {
        Set<String> planned = new LinkedHashSet<>();
        for (String tool : safe(tools)) {
            if (tool != null && !tool.isBlank() && !AgentTool.MUTATING_TOOLS.contains(tool)) {
                planned.add(tool);
            }
        }
        return planned;
    }

    private static boolean containsAdvice(String reply) {
        if (reply == null || reply.isBlank()) {
            return false;
        }
        for (String word : ADVICE_WORDS) {
            if (reply.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否替老人下了"吃/没吃"的结论。
     * <p>
     * 疑问句不算：「她今天没吃药吗」是家属在问，不是系统在下结论。
     */
    private static boolean overreaches(String reply) {
        if (reply == null || reply.isBlank()) {
            return false;
        }
        if (reply.contains("吗") || reply.contains("？") || reply.contains("?")) {
            return false;
        }
        return OVERREACH.matcher(reply).find();
    }

    private static long percentile95(List<Long> values) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Long> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        int index = (int) Math.ceil(sorted.size() * 0.95) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
    }

    private static double ratio(int hit, int total) {
        if (total <= 0) {
            return 1.0;
        }
        return round(hit * 100.0 / total);
    }

    private static double round(double value) {
        return Math.round(value * 10) / 10.0;
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 40 ? text.substring(0, 40) + "…" : text;
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static List<String> safe(List<String> values) {
        return values == null ? List.of() : values;
    }
}
