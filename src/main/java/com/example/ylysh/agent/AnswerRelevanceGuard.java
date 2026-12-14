package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 答复相关性闸门：判断「这段话到底是不是在回答这个问题」。
 * <p>
 * 与 {@link GroundingGuard} 的分工：
 * <ul>
 *   <li>{@code GroundingGuard} 管<b>数字</b>：答复里的数字有没有出处、有没有挂错指标；</li>
 *   <li>{@code AgentReasoningVerifier} 管<b>语义复核</b>：让模型再读一遍，指出答非所问或越界；</li>
 *   <li>本类管<b>可确定的底线</b>：知识库没有命中时不能编，只有相关命中时必须提示不完全匹配，
 *       答复必须和问题或命中条目有共同主题词。</li>
 * </ul>
 * 模型复核可能超时、关闭或返回格式错误，此时会静默放行；本闸门不依赖模型，始终执行。
 * <p>
 * 局限必须说清楚：只做词面与结构校验，不理解医学语义，也不能证明答复中的每一句都正确；
 * 它拦的是「明显跑题」「无依据硬答」这两类最容易被家属感知为幻觉的问题。
 */
public final class AnswerRelevanceGuard {

    /** 知识检索工具名：只有它需要额外核对引用与命中层级 */
    private static final String KNOWLEDGE_TOOL = "knowledge.search";

    /** 对外声明的校验范围，供接口与文档如实标注 */
    public static final String SCOPE = "知识类答复是否引用命中条目、无命中时是否明确说查不到、"
            + "答复与问题/命中条目是否有共同主题词；非知识类答复在用户要求执行动作时，"
            + "不得改答为数据汇报；只做词面与结构校验，不判断医学正确性";

    /** 写操作动词：出现说明用户要的是「做事」，不是「看数据」 */
    private static final List<String> ACTION_MARKERS = List.of(
            "新增", "添加", "加入", "纳入", "记上", "加个", "加上", "创建", "新建", "建个",
            "修改", "改成", "删除", "删掉", "停用", "换成", "转工单");

    /**
     * 处置回执：答复承认了动作状态（已做 / 未做 / 待确认）。
     * 出现任意一条就认为答复在回应「做事」这件事，不再按数据汇报判负。
     */
    private static final List<String> ACTION_ACK_MARKERS = List.of(
            "已添加", "已新增", "已创建", "已更新", "已修改", "已删除", "已停用", "已完成",
            "已记录", "已提交", "已转", "已为您", "还没有创建", "尚未创建", "未创建", "没有创建",
            "需要先确认", "请提供", "请确认", "无法执行", "不能直接", "不能自动");

    /** 数据汇报词：出现说明答复在报指标，而不是在处置请求 */
    private static final List<String> REPORT_MARKERS = List.of(
            "依从率", "达标率", "近14天", "近 14 天", "近7天", "近 7 天", "近30天", "近 30 天",
            "统计", "记录显示", "数据显示", "平均值", "命中", "共查询到");

    private static final List<String> REFUSAL_MARKERS = List.of(
            "未收录", "没有收录", "暂未", "暂无", "没有相关", "无相关", "未找到", "没有找到",
            "查不到", "没有查到", "无法回答", "换个问法", "咨询医生", "咨询药师", "请医生", "请药师");

    private static final List<String> RELATED_MARKERS = List.of(
            "没有完全匹配", "不完全匹配", "相关参考", "仅供参考", "内容较早");

    /**
     * 同义归并：把「吃药/服药/用药」这类同一主题的不同说法收敛成一个词，
     * 否则家属问「忘记吃药怎么办」、条目写「漏服怎么处理」时会因为用词不同被判成跑题。
     */
    private static final Map<String, String> CANONICAL = canonical();

    /** 疑问词、连接词组成的双字组：在任何答复里都可能出现，不能拿来证明相关 */
    private static final Set<String> STOP_BIGRAMS = Set.of(
            "怎么", "什么", "是否", "有没", "没有", "可以", "需要", "应该", "建议", "注意",
            "老人", "家属", "情况", "问题", "时候", "一个", "这个", "那个", "还有", "就是",
            "不要", "不能", "如果", "以及", "进行", "出现", "可能", "我们", "你们", "他们",
            "的话", "了吗", "呢吗", "的是", "是不", "不是", "怎样", "如何", "哪些",
            "一下", "一点", "比较", "非常", "已经", "正在", "然后", "但是");

    /** 功能字：双字组里两个字都是功能字时丢弃，避免「她的」「了吗」被当成主题词 */
    private static final Set<Character> STOP_CHARS = Set.of(
            '的', '了', '吗', '呢', '啊', '吧', '呀', '么', '是', '有', '没', '和', '与', '就',
            '都', '也', '还', '要', '会', '能', '把', '被', '在', '对', '给', '我', '你', '他',
            '她', '它', '们', '这', '那', '个', '些', '上', '下', '里', '着', '过', '得', '地');

    private AnswerRelevanceGuard() {
    }

    /** 没有知识类工具结果时的默认结论，供编排层初始化使用 */
    public static Verdict skip() {
        return Verdict.skip();
    }

    /**
     * 校验结果。
     *
     * @param onTopic 是否通过
     * @param reasons 未通过原因；通过时为空
     * @param scope   校验范围声明
     */
    public record Verdict(boolean onTopic, List<String> reasons, String scope) {

        /** 没有知识类工具结果时的默认结论：不干预数据问答 */
        public static Verdict skip() {
            return new Verdict(true, List.of(), SCOPE);
        }

        public String text() {
            return onTopic ? "答复与问题、命中知识存在共同主题词"
                    : "答复可能答非所问：" + String.join("；", reasons);
        }
    }

    /**
     * 执行校验。
     *
     * @param question 用户原问题
     * @param results  本轮工具结果
     * @param reply    最终答复
     */
    public static Verdict check(String question, List<Map<String, Object>> results, String reply) {
        if (reply == null || reply.isBlank()) {
            return new Verdict(false, List.of("答复为空"), SCOPE);
        }
        Map<String, Object> knowledge = knowledgeOf(results);
        if (knowledge == null) {
            return dataScopeVerdict(question, reply);
        }
        Map<String, Object> data = map(knowledge.get("data"));
        List<Map<String, Object>> hits = rows(data.get("hits"));
        String tier = text(data.get("tier"));
        List<String> reasons = new ArrayList<>();

        if (hits.isEmpty() || "unknown".equals(tier)) {
            // 没有可用条目时，唯一安全的答案是「没查到」；用自己的常识补全就是最典型的幻觉
            if (!containsAny(reply, REFUSAL_MARKERS)) {
                reasons.add("知识库无可用条目，但答复没有说明查不到");
            }
        } else {
            if ("related".equals(tier)
                    && !containsAny(reply, RELATED_MARKERS)
                    && !containsAny(reply, titles(hits))) {
                reasons.add("只有相关命中，但答复没有提示不完全匹配");
            }
            if (!sharesTopic(question, hits, reply)) {
                reasons.add("答复与用户问题、命中知识都没有共同主题词");
            }
        }
        return new Verdict(reasons.isEmpty(), reasons, SCOPE);
    }

    /**
     * 非知识类问答的相关性底线：用户要求「做事」时，答复去汇报数据就是答非所问。
     * <p>
     * 典型病例：「帮我新增一条用药计划」→「近 14 天依从率 0%」。这句话的数字确实来自数据库，
     * {@link GroundingGuard} 会放行（有出处），但它根本没有回应「计划建没建」。
     * <p>
     * 三个条件同时成立才判负，避免误杀正常答复：问题含写操作动词、答复没有任何处置回执、
     * 答复在汇报指标。像「已为您查询近 14 天依从率」有回执，会照常放行。
     */
    private static Verdict dataScopeVerdict(String question, String reply) {
        if (containsAny(question, ACTION_MARKERS)
                && !containsAny(reply, ACTION_ACK_MARKERS)
                && containsAny(reply, REPORT_MARKERS)) {
            return new Verdict(false,
                    List.of("用户要求的是执行动作，答复却在汇报数据，没有回应请求本身"), SCOPE);
        }
        return Verdict.skip();
    }

    /**
     * 答复是否与问题或命中条目共享主题词。
     * <p>
     * 先看问题原话，再看命中标题，最后才放宽到正文——正文很长，允许共享 3 个实词即视为同主题，
     * 避免只用一句「建议」就蒙混过关。
     */
    private static boolean sharesTopic(String question, List<Map<String, Object>> hits, String reply) {
        Set<String> replyTerms = terms(reply);
        if (replyTerms.isEmpty()) {
            return false;
        }
        if (intersects(replyTerms, terms(question))) {
            return true;
        }
        StringBuilder titles = new StringBuilder();
        StringBuilder contents = new StringBuilder();
        int used = 0;
        for (Map<String, Object> hit : hits) {
            titles.append(text(hit.get("title"))).append(' ');
            if (used < 2) {
                contents.append(text(hit.get("content"))).append(' ');
                used++;
            }
        }
        if (intersects(replyTerms, terms(titles.toString()))) {
            return true;
        }
        Set<String> contentTerms = terms(contents.toString());
        int shared = 0;
        for (String term : replyTerms) {
            if (contentTerms.contains(term) && ++shared >= 3) {
                return true;
            }
        }
        return false;
    }

    /** 取本轮知识检索结果；没有该工具时返回 null */
    private static Map<String, Object> knowledgeOf(List<Map<String, Object>> results) {
        if (results == null) {
            return null;
        }
        for (Map<String, Object> result : results) {
            if (result != null && KNOWLEDGE_TOOL.equals(text(result.get("tool")))) {
                return result;
            }
        }
        return null;
    }

    private static List<String> titles(List<Map<String, Object>> hits) {
        List<String> titles = new ArrayList<>();
        for (Map<String, Object> hit : hits) {
            String title = text(hit.get("title"));
            if (!title.isBlank()) {
                titles.add(title);
            }
        }
        return titles;
    }

    /**
     * 抽取主题词：同义归并 → 去标点 → 生成中文双字组 → 过滤疑问词与纯功能字。
     */
    static Set<String> terms(String text) {
        Set<String> result = new LinkedHashSet<>();
        if (text == null || text.isBlank()) {
            return result;
        }
        String normalized = text.toLowerCase();
        for (Map.Entry<String, String> entry : CANONICAL.entrySet()) {
            normalized = normalized.replace(entry.getKey(), entry.getValue());
        }
        normalized = normalized.replaceAll("[^\\p{IsHan}a-z0-9]+", " ");
        for (String segment : normalized.split("\\s+")) {
            if (segment.length() < 2) {
                continue;
            }
            for (int i = 0; i + 1 < segment.length(); i++) {
                String gram = segment.substring(i, i + 2);
                if (STOP_BIGRAMS.contains(gram)) {
                    continue;
                }
                if (STOP_CHARS.contains(gram.charAt(0)) && STOP_CHARS.contains(gram.charAt(1))) {
                    continue;
                }
                result.add(gram);
            }
        }
        return result;
    }

    private static boolean intersects(Set<String> left, Set<String> right) {
        for (String item : left) {
            if (right.contains(item)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String text, List<String> markers) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (String marker : markers) {
            if (!marker.isBlank() && text.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, String> canonical() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("忘记吃", "漏吃");
        map.put("不记得吃", "漏吃");
        map.put("漏服", "漏吃");
        map.put("忘吃", "漏吃");
        map.put("漏吃", "漏吃");
        map.put("服药", "吃药");
        map.put("用药", "吃药");
        map.put("应服", "吃药");
        map.put("服用", "吃药");
        map.put("口服", "吃药");
        map.put("吃药", "吃药");
        map.put("依从", "吃药");
        map.put("副作用", "不良反应");
        map.put("不良反应", "不良反应");
        map.put("中风", "卒中");
        map.put("脑梗", "卒中");
        map.put("脑卒中", "卒中");
        map.put("噎住", "噎食");
        map.put("卡喉", "噎食");
        map.put("呛到", "噎食");
        map.put("医院", "就医");
        map.put("急诊", "就医");
        map.put("就诊", "就医");
        map.put("护理", "照护");
        map.put("照护", "照护");
        // 长键先替换，避免「脑卒中」被「卒中」拆开后留下残字
        List<Map.Entry<String, String>> entries = new ArrayList<>(map.entrySet());
        entries.sort(Comparator.comparingInt((Map.Entry<String, String> e) -> e.getKey().length()).reversed());
        Map<String, String> ordered = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : entries) {
            ordered.put(entry.getKey(), entry.getValue());
        }
        return ordered;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> raw ? (Map<String, Object>) raw : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> raw) {
                rows.add((Map<String, Object>) raw);
            }
        }
        return rows;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}