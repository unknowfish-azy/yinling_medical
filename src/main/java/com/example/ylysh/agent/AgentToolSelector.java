package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 工具发现与裁剪：把注册表里的全部工具收窄到本轮最相关的一小组，再下发给大模型。
 * <p>
 * 参考 GitHub 上主流的渐进式工具披露（progressive tool disclosure）做法：
 * Spring AI 的 Tool Search Tool 在工具规模变大后，只把检索命中的工具定义放进请求，
 * 官方基准里可减少 34%~64% 的提示词 token；OpenAI 的工具调用实践也建议单次下发的
 * 工具数量保持在一二十个以内，工具过多时模型更容易选错或漏调。
 * <p>
 * 这里的实现不引入向量库，完全用本地可解释的信号排序：
 * <ul>
 *   <li><b>必保留项</b>：本地意图规划、页面/角色兜底、追问沿用的工具——
 *       这些是"已经确定要查"的，裁剪绝不能把它们丢掉；</li>
 *   <li><b>相关度</b>：意图表分数 + 中文双字词命中 + 标题命中加权 + 实词单字兜底；</li>
 *   <li><b>无信号兜底</b>：相关度不足时用高频核心工具补足，避免只下发一两个无关工具。</li>
 * </ul>
 * 这层只做<b>候选集收窄</b>，不替模型决定调用顺序：写操作仍需二次确认，
 * 数字事实校验与降级链路都不变；配置 {@code care.agent.max-tools-per-call=0} 可回到全量下发。
 */
public final class AgentToolSelector {

    /** 单次下发的默认工具上限；0 表示不裁剪（保持历史全量行为） */
    public static final int DEFAULT_LIMIT = 12;

    /** 相关度不足时至少补足的工具数，避免候选集过窄 */
    private static final int MIN_EXPOSED = 6;

    /** 无相关信号时补足的高频工具，与综合体检、常用家属问法保持一致 */
    private static final List<String> CORE_TOOLS = List.of(
            "elder.profile", "medical.record", "plan.list", "record.adherence",
            "record.alerts", "risk.score", "sos.pending", "knowledge.search",
            "device.status", "location.track", "report.weekly", "task.list");

    /**
     * 疑问/指代类虚词：几乎所有工具描述里都有，参与重叠打分只会制造噪声。
     * 刻意保留"药、测、查、看、提醒"这类有业务含义的字。
     */
    private static final Set<Character> STOP_CHARS = Set.of(
            '的', '了', '吗', '呢', '吧', '啊', '呀', '哦', '嗯', '是', '在', '有',
            '和', '与', '及', '就', '也', '都', '还', '很', '太', '请', '帮', '我',
            '你', '您', '她', '他', '它', '这', '那', '个', '哪', '什', '么', '怎',
            '多', '少', '能', '可', '以', '要', '会', '一', '下');

    private AgentToolSelector() {
    }

    /**
     * 选出本轮要下发的工具名。
     *
     * @param question    用户原问题
     * @param candidates  当前角色可见的全部工具
     * @param mustInclude 必保留的工具名（意图、页面兜底、追问沿用）
     * @param limit       上限；{@code <=0} 表示不裁剪
     * @return 工具名列表：必保留项在前，其余按相关度从高到低
     */
    public static List<String> select(String question, Collection<AgentTool> candidates,
                                      Collection<String> mustInclude, int limit) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        Map<String, AgentTool> byName = new LinkedHashMap<>();
        for (AgentTool tool : candidates) {
            if (tool != null && tool.name() != null && !tool.name().isBlank()) {
                byName.put(tool.name(), tool);
            }
        }
        if (byName.isEmpty()) {
            return List.of();
        }

        LinkedHashSet<String> fixed = new LinkedHashSet<>();
        if (mustInclude != null) {
            for (String name : mustInclude) {
                if (name != null && byName.containsKey(name)) {
                    fixed.add(name);
                }
            }
        }

        if (limit <= 0 || byName.size() <= limit) {
            // 关闭裁剪，或候选本来就不多：保持原来的全量下发，必保留项仍然排在最前
            LinkedHashSet<String> all = new LinkedHashSet<>(fixed);
            all.addAll(byName.keySet());
            return new ArrayList<>(all);
        }

        Map<String, Integer> intentScores = AgentIntentPlanner.scores(question);
        List<Map.Entry<String, Integer>> ranked = new ArrayList<>();
        for (Map.Entry<String, AgentTool> entry : byName.entrySet()) {
            if (fixed.contains(entry.getKey())) {
                continue;
            }
            int score = score(question, entry.getValue(), intentScores);
            if (score > 0) {
                ranked.add(Map.entry(entry.getKey(), score));
            }
        }
        ranked.sort((left, right) -> {
            int byScore = Integer.compare(right.getValue(), left.getValue());
            if (byScore != 0) {
                return byScore;
            }
            // 同分时只读工具优先：写操作本来就要二次确认，少占一个名额
            boolean leftMutating = byName.get(left.getKey()).mutating();
            boolean rightMutating = byName.get(right.getKey()).mutating();
            if (leftMutating != rightMutating) {
                return leftMutating ? 1 : -1;
            }
            return 0;
        });

        LinkedHashSet<String> selected = new LinkedHashSet<>(fixed);
        for (Map.Entry<String, Integer> entry : ranked) {
            if (selected.size() >= limit) {
                break;
            }
            selected.add(entry.getKey());
        }
        // 相关信号太少（例如只问了"最近怎么样"）：用高频工具补足，保证模型有数可查
        int floor = Math.min(limit, MIN_EXPOSED);
        if (selected.size() < floor) {
            for (String name : CORE_TOOLS) {
                if (selected.size() >= floor) {
                    break;
                }
                if (byName.containsKey(name)) {
                    selected.add(name);
                }
            }
        }
        return new ArrayList<>(selected);
    }

    /**
     * 能力域：同名域里的工具回答的是同一类问题，只要命中一个，就应该把同域其它工具一起下发。
     * <p>
     * 起因是实测里问「药都还剩下多少」只命中了用药计划工具：关键词规划命中了 plan.list，
     * 库存工具因为不在候选集里，模型即使想查也没有手。按域补齐后，「查药」这一类问题
     * 一定能看到库存、剂量、应服台账等全部同域工具。
     */
    static String domainOf(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return "";
        }
        int dot = toolName.indexOf('.');
        String prefix = dot < 0 ? toolName : toolName.substring(0, dot);
        return switch (prefix) {
            case "plan", "dose", "record", "stock", "adherence" -> "medication";
            case "elder", "family", "care", "caregiver" -> "family";
            case "vital", "followup", "case", "medical", "report", "photo" -> "clinical";
            case "device", "geofence", "location" -> "device";
            case "notify", "alert" -> "notify";
            case "knowledge", "trend", "risk", "memory" -> "insight";
            case "task", "automation", "workflow" -> "task";
            case "workorder", "sos" -> "community";
            default -> prefix;
        };
    }

    /**
     * 按能力域把种子工具扩展到同域的全部候选工具。
     *
     * @param seeds      已确定要用的工具名
     * @param candidates 当前角色可见的全部工具
     * @return 同域工具名，顺序与候选一致
     */
    public static List<String> withDomainPeers(Collection<String> seeds, Collection<AgentTool> candidates) {
        if (seeds == null || seeds.isEmpty() || candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        Set<String> domains = new LinkedHashSet<>();
        for (String seed : seeds) {
            String domain = domainOf(seed);
            if (!domain.isBlank()) {
                domains.add(domain);
            }
        }
        if (domains.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (AgentTool tool : candidates) {
            if (tool != null && !tool.name().isBlank() && domains.contains(domainOf(tool.name()))) {
                result.add(tool.name());
            }
        }
        return result;
    }

    /** 单个工具与问题的相关度；0 表示没有可解释的命中 */
    static int score(String question, AgentTool tool, Map<String, Integer> intentScores) {
        if (tool == null || question == null || question.isBlank()) {
            return 0;
        }
        String normalizedQuestion = normalize(question);
        String title = normalize(tool.title());
        String description = normalize(tool.description());
        String name = tool.name() == null ? "" : tool.name().replace('.', ' ');
        String text = name + " " + title + " " + description;

        int score = 3 * intentScores.getOrDefault(tool.name(), 0);
        for (String bigram : bigrams(normalizedQuestion)) {
            if (text.contains(bigram)) {
                score += 2;
            }
            if (title.contains(bigram)) {
                score += 2;
            }
        }
        for (char content : contentChars(normalizedQuestion)) {
            if (text.indexOf(content) >= 0) {
                score += 1;
            }
        }
        return score;
    }

    /** 中文双字词 + 英文/数字整词：中文不分词时，双字比单字更能代表意图 */
    private static List<String> bigrams(String text) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        StringBuilder run = new StringBuilder();
        for (int i = 0; i <= text.length(); i++) {
            char c = i < text.length() ? text.charAt(i) : ' ';
            if (i < text.length() && Character.isLetterOrDigit(c)) {
                run.append(c);
            } else {
                flushBigrams(run, result);
                run.setLength(0);
            }
        }
        return new ArrayList<>(result);
    }

    private static void flushBigrams(StringBuilder run, LinkedHashSet<String> out) {
        int length = run.length();
        if (length < 2) {
            return;
        }
        boolean ascii = true;
        for (int i = 0; i < length; i++) {
            if (run.charAt(i) > 127) {
                ascii = false;
                break;
            }
        }
        if (ascii) {
            out.add(run.toString());
            return;
        }
        for (int i = 0; i + 1 < length; i++) {
            out.add(run.substring(i, i + 2));
        }
    }

    /** 问题里的实词单字：口语说法与工具描述用词不一致时的兜底信号 */
    private static Set<Character> contentChars(String text) {
        LinkedHashSet<Character> chars = new LinkedHashSet<>();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isIdeographic(c) && !STOP_CHARS.contains(c)) {
                chars.add(c);
            }
        }
        return chars;
    }

    /** 归一化：全角转半角、统一小写、标点转空格，保留中英文与数字 */
    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        boolean pendingSpace = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c >= '！' && c <= '～') {
                c = (char) (c - 0xFEE0);
            }
            if (Character.isLetterOrDigit(c)) {
                if (pendingSpace && sb.length() > 0) {
                    sb.append(' ');
                }
                pendingSpace = false;
                sb.append(c);
            } else {
                pendingSpace = true;
            }
        }
        return sb.toString();
    }
}
