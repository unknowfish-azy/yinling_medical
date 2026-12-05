package com.example.ylysh.agent;

import com.example.ylysh.service.knowledge.KnowledgeEvidenceGrade;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 用药安全底线闸门：拦住「替老人下结论」和「越界给药嘱」两类高危表述。
 * <p>
 * 与 {@link AnswerRelevanceGuard} 的分工：后者管「有没有答到点上、有没有引用知识」，
 * 本类管「答得再对，也不能说系统没有依据的话」。典型错误是把
 * “已确认 0 剂 / 还没收到确认”写成“她今天没吃药”，或直接建议“立即补服、加倍、停药”。
 * 这类表述会让家属立刻采取行动，风险高于普通答非所问，因此不依赖模型复核，始终执行。
 * <p>
 * 只做短语级规则，不理解医学语义；命中后由编排层回退到证据模板，而不是改写原句。
 */
public final class AnswerSafetyGuard {

    /** 规则版本：增删规则时递增，并参与答复缓存键，避免旧答复跨版本复用 */
    public static final String VERSION = "1.2";

    public static final String SCOPE = "拦截「没吃药」等替老人下结论的断言，以及无 A/B 级知识依据的"
            + "补服/加减停药建议；属短语级规则，不判断医学正确性";

    /** 把“未收到确认”说成“没吃药”：记录为空不等于老人没吃 */
    private static final List<String> NON_ADHERENCE_ASSERTIONS = List.of(
            "没吃药", "没服药", "未吃药", "未服药", "没有吃药", "没有服药",
            "不吃药了", "断药了", "今天没吃", "今天未吃",
            "未按时服药", "未按时吃药", "没有按时服药", "没按时服药",
            "没有按时吃药", "没按时吃药", "尚未服药", "还没服药",
            "今天未服药", "今天没服药");

    /** 越界药嘱：没有知识条目依据时不允许出现 */
    private static final List<String> UNSAFE_MEDICATION_ADVICE = List.of(
            "立即补服", "赶紧补服", "马上补服", "尽快补服", "建议补服", "协助补服",
            "应补服", "需要补服", "建议立即补服", "建议尽快补服",
            "加倍服用", "吃双倍", "剂量加倍", "双倍剂量",
            "自行停药", "先停药", "停药观察", "停两天", "停掉", "停用", "把药停了",
            "停掉降压药", "停掉降糖药",
            "减少剂量", "增加剂量", "加量", "减量", "多吃一片", "少吃一片",
            "换一种药", "换药试试");

    private AnswerSafetyGuard() {
    }

    public record Verdict(boolean safe, List<String> reasons) {

        public static Verdict skip() {
            return new Verdict(true, List.of());
        }

        public String text() {
            return safe ? "未发现替老人下结论或越界药嘱"
                    : "存在用药安全风险：" + String.join("；", reasons);
        }
    }

    public static Verdict skip() {
        return Verdict.skip();
    }

    /**
     * @param results 本轮工具结果；有知识命中时，引用条目里的“补服”属于有依据的科普
     * @param reply   最终答复
     */
    public static Verdict check(List<Map<String, Object>> results, String reply) {
        if (reply == null || reply.isBlank()) {
            return Verdict.skip();
        }
        List<String> reasons = new ArrayList<>();
        if (containsAny(reply, NON_ADHERENCE_ASSERTIONS)) {
            reasons.add("把“未收到服药确认”写成“没吃药”，替老人下了结论");
        }
        if (containsAny(reply, UNSAFE_MEDICATION_ADVICE) && !hasSupportingKnowledge(results)) {
            reasons.add(hasKnowledgeHit(results)
                    ? "仅有 C 级证据，不能据此给出补服/加减停药建议"
                    : "没有知识条目依据却给出补服/加减停药建议");
        }
        return new Verdict(reasons.isEmpty(), reasons);
    }

    /**
     * 是否存在可支撑高风险用药表述的知识命中。
     * 旧结果没有 {@code evidenceLevel} 时按可用处理，避免升级后把历史缓存判成无依据；
     * 明确标为 C 级的条目属于「证据不足」，不得单独支撑补服/加减量/停药。
     */
    private static boolean hasSupportingKnowledge(List<Map<String, Object>> results) {
        if (results == null) {
            return false;
        }
        for (Map<String, Object> result : results) {
            if (result == null || !"knowledge.search".equals(String.valueOf(result.get("tool")))) {
                continue;
            }
            Object data = result.get("data");
            if (!(data instanceof Map<?, ?> map) || !(map.get("hits") instanceof List<?> hits)) {
                continue;
            }
            for (Object item : hits) {
                if (!(item instanceof Map<?, ?> hit)) {
                    continue;
                }
                String level = hit.get("evidenceLevel") == null
                        ? "" : String.valueOf(hit.get("evidenceLevel"));
                if (level.isBlank() || KnowledgeEvidenceGrade.supportsHighRiskAdvice(level)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasKnowledgeHit(List<Map<String, Object>> results) {
        if (results == null) {
            return false;
        }
        for (Map<String, Object> result : results) {
            if (result == null || !"knowledge.search".equals(String.valueOf(result.get("tool")))) {
                continue;
            }
            Object data = result.get("data");
            if (data instanceof Map<?, ?> map && map.get("hits") instanceof List<?> hits && !hits.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String text, List<String> phrases) {
        for (String phrase : phrases) {
            if (text.contains(phrase)) {
                return true;
            }
        }
        return false;
    }
}