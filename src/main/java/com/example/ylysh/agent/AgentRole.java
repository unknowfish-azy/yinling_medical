package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 智能体的角色分工。
 * <p>
 * 参考项目把助手拆成「问答 / 简历 / 计划」三个模式，每个模式一套提示词。
 * 这边的场景是照护决策，拆法不同，但解决的是同一个问题：
 * <b>一个问题里塞进所有工具和所有口吻，模型就会跑偏</b>——
 * 问「怎么劝她吃药」，它可能去查位置轨迹；问「今天要注意什么」，它可能只答一句「注意用药」。
 * <p>
 * 三条边界：
 * <ul>
 *   <li>角色只约束「模型能看到哪些工具」与「兜底取数顺序」，<b>不阻断明确意图</b>：
 *       用户在「沟通话术」里问「她今天吃了吗」，仍然按意图取数，不会被角色拦掉；</li>
 *   <li>角色不改判分、不改结论，同一份数据换个角色问，事实必须一致；</li>
 *   <li>角色提示词是<b>追加段</b>，基础安全规则（先取数、写操作二次确认、不替代医嘱）
 *       任何角色都不放宽。</li>
 * </ul>
 */
public final class AgentRole {

    public static final String SAFETY = "safety";
    public static final String ADHERENCE = "adherence";
    public static final String COMMUNICATE = "communicate";
    public static final String BRIEF = "brief";

    private static final String BASE_RULES = "以下角色要求不能放宽上面任何一条安全规则；"
            + "与安全规则冲突时，以安全规则为准。";

    /**
     * @param tools         该角色下发给模型的工具白名单，<b>空表示不限</b>（保持默认全量能力）
     * @param fallbackTools  用户没点明意图时的取数顺序；空表示沿用页面上下文兜底
     * @param completePlan   意图落在 fallbackTools 范围内时，是否补齐整套。
     *                       只有「今日简报」为 true：简报的三段（要做什么 / 有没有异常 / 风险趋势）
     *                       分别要用药计划、预警、依从率与风险分，缺一段就只能靠猜。
     */
    public record Role(String key, String label, String desc,
                       List<String> tools, List<String> fallbackTools, boolean completePlan,
                       List<String> quickQuestions, String promptSuffix) {
    }

    private static final Map<String, Role> ROLES = new LinkedHashMap<>();

    static {
        register(new Role(
                SAFETY,
                "用药安全",
                "查档案、在服清单、冲突、剂量与依从率，任何问题都能问",
                List.of(),
                List.of(),
                false,
                List.of("她最近用药情况怎么样？",
                        "这些药能一起吃吗？",
                        "帮我评估未来 24 小时的漏服风险",
                        "今天有没有需要处理的异常？"),
                ""));

        register(new Role(
                ADHERENCE,
                "依从复盘",
                "只看「吃了没有、漏在哪、有没有好转」，用来做每周复盘",
                List.of("record.adherence", "plan.list", "record.alerts", "risk.score",
                        "dose.check", "report.weekly", "medical.record", "memory.list",
                        "trend.insight", "task.list", "plan.review"),
                List.of("record.adherence", "plan.list", "record.alerts"),
                false,
                List.of("她最近 7 天依从率多少？",
                        "漏服集中在哪个时段？",
                        "上周和这周比有没有好转？",
                        "哪几味药最容易漏？"),
                "当前是「依从性复盘」模式：先用应服/已确认/依从率说清现状，再指出最值得改的一件事。"
                        + "只说记录与统计，不评价老人本人，不下诊断。"));

        register(new Role(
                COMMUNICATE,
                "沟通话术",
                "把查到的事实转成家属能当面说的话，不说教",
                List.of("record.adherence", "record.alerts", "risk.score", "plan.list",
                        "knowledge.search", "medical.record", "memory.list", "trend.insight",
                        "task.list"),
                List.of("record.adherence", "record.alerts"),
                false,
                List.of("怎么跟她说要按时吃药？",
                        "她不愿测血压，该怎么开口？",
                        "她总说药吃过了，怎么确认？",
                        "怎么劝她少吃盐？"),
                "当前是「沟通话术」模式：把工具查到的事实转成家属能直接对老人说的 2~3 句话。"
                        + "称呼用「妈 / 爸 / 奶奶」这类家里平时叫的，不要用「亲爱的」；"
                        + "用陈述句把要求说成提议（「我们一起……」「我帮您把药分好」），只给一个具体做法；"
                        + "不追问、不反问、不说教、不吓唬。"
                        + "事实不足时先说明还缺哪项信息，不要替老人编造想法或情绪。"));

        register(new Role(
                BRIEF,
                "今日简报",
                "一键看今天要做什么、有没有异常、风险在往哪走",
                List.of("record.alerts", "plan.list", "record.adherence", "risk.score"),
                List.of("record.alerts", "plan.list", "record.adherence", "risk.score"),
                true,
                List.of("今天的照护简报",
                        "今天有什么需要我处理的？",
                        "这周比上周好还是差？"),
                "当前是「今日简报」模式：按「今天还要做什么 → 有没有异常 → 风险趋势」三句说清，"
                        + "每个数字都必须来自工具；没有异常就直接说没有异常，不要凑内容，"
                        + "也不要罗列全部药品，只提需要处理的那几件。"
                        + "用药计划、异常预警、依从率、风险分四项都要先查；"
                        + "缺哪项就说哪项没查到，不要用别项数据代替，尤其不能在没有风险分时说「无风险」。"));
    }

    private static void register(Role role) {
        ROLES.put(role.key(), role);
    }

    private AgentRole() {
    }

    /** 解析角色：未知、空白一律回退到默认角色，不抛错打断问答 */
    public static Role of(String key) {
        String normalized = key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
        Role role = ROLES.get(normalized);
        return role == null ? ROLES.get(SAFETY) : role;
    }

    public static Role safety() {
        return ROLES.get(SAFETY);
    }

    public static List<Role> all() {
        return new ArrayList<>(ROLES.values());
    }

    /** 下发给前端的角色清单（含快捷问题），前端据此渲染切换条 */
    public static List<Map<String, Object>> catalog() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Role role : ROLES.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", role.key());
            row.put("label", role.label());
            row.put("desc", role.desc());
            row.put("quickQuestions", role.quickQuestions());
            row.put("toolCount", role.tools().isEmpty() ? -1 : role.tools().size());
            rows.add(row);
        }
        return rows;
    }

    /** 该角色是否放行某个工具：白名单为空表示不限 */
    public static boolean allows(Role role, String toolName) {
        if (role == null || role.tools().isEmpty()) {
            return true;
        }
        return role.tools().contains(toolName);
    }

    /**
     * 角色提示词追加段。默认角色没有追加段，保持基础提示不变。
     */
    public static String promptSuffix(Role role) {
        if (role == null || role.promptSuffix() == null || role.promptSuffix().isBlank()) {
            return "";
        }
        return role.promptSuffix() + BASE_RULES;
    }
}
