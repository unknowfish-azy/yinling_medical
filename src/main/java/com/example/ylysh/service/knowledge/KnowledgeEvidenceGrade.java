package com.example.ylysh.service.knowledge;

import java.util.List;

/**
 * 知识证据分级：按来源权威性与复核状态给命中条目打 A/B/C，供检索结果、证据链与安全闸门共用。
 * <p>
 * 分级只描述「这条知识本身有多可靠」，不判断具体病例，也不替代医生或药师：
 * <ul>
 *   <li>{@code A}：官方说明书或权威指南/共识，且有明确发布机构与未过期复核日期；</li>
 *   <li>{@code B}：有来源或发布机构且已复核，但未同时满足 A 的权威条件；</li>
 *   <li>{@code C}：缺来源/缺发布机构/缺复核，或复核已过期，只能提供一般性信息。</li>
 * </ul>
 * C 级证据不得单独支撑补服、加减量、停药等个性化高风险用药建议。
 */
public final class KnowledgeEvidenceGrade {

    public static final String A = "A";
    public static final String B = "B";
    public static final String C = "C";

    /** 官方或全国性学术组织的发布机构 */
    private static final List<String> AUTHORITATIVE_ISSUERS = List.of(
            "国家药品监督管理局", "国家药监局", "国家卫生健康委", "国家中医药管理局",
            "国家疾病预防控制局", "中国疾病预防控制中心", "民政部", "工业和信息化部",
            "中华医学会", "中华护理学会", "中华口腔医学会",
            "世界卫生组织", "WHO",
            "中国营养学会", "中国抗癫痫协会", "中国医师协会", "中国老年医学学会",
            "中国高血压", "中国成人血脂异常防治指南修订联合委员会");

    /** 可追溯到说明书、指南、共识或诊疗规范的来源描述 */
    private static final List<String> AUTHORITATIVE_SOURCES = List.of(
            "说明书", "指南", "共识", "规范", "临床路径", "诊疗");

    private KnowledgeEvidenceGrade() {
    }

    /**
     * @param source   条目来源，如《中国高血压防治指南》
     * @param issuer   发布机构，如中华医学会老年医学分会
     * @param reviewed 本库人工复核日期
     * @param stale    复核日期是否已超过有效期
     */
    public static String of(String source, String issuer, String reviewed, boolean stale) {
        if (stale || blank(reviewed)) {
            return C;
        }
        boolean hasSource = !blank(source);
        boolean hasIssuer = !blank(issuer);
        if (!hasSource && !hasIssuer) {
            return C;
        }
        if (hasSource && hasIssuer
                && matchesAny(issuer, AUTHORITATIVE_ISSUERS)
                && matchesAny(source, AUTHORITATIVE_SOURCES)) {
            return A;
        }
        return B;
    }

    /** 是否可用于支撑补服/加减量/停药这类个性化高风险用药表述 */
    public static boolean supportsHighRiskAdvice(String level) {
        return A.equals(level) || B.equals(level);
    }

    private static boolean matchesAny(String text, List<String> keywords) {
        if (text == null) {
            return false;
        }
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}