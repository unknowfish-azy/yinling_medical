package com.example.ylysh.agent;

import com.example.ylysh.service.MedicationMetrics;

/**
 * 依从率在「对话里」该怎么讲。
 * <p>
 * 口径本身在 {@link MedicationMetrics}（依从率 = 已确认 ÷ max(应服, 已知结果)），这里只解决
 * 一个措辞问题：<b>应服了 6 剂、一条结果都还没收到时，算出的是 0%，但它不是「依从率 0%」</b>。
 * <p>
 * 实测过：模型拿到「应服 6 剂、已确认 0 剂，依从率 0%」，会答成
 * 「老人依从率为 0%，请确认是否按时服药」——听着像一天都没吃药，其实只是还没有人确认。
 * 这类把「没记录」说成「没做到」的表述，在照护场景里会直接导致家属误判，也会冤枉老人。
 * <p>
 * 三条规则：
 * <ul>
 *   <li>没有任何结果（known=0）就不报百分比，直接说「还没有确认或漏服记录」；</li>
 *   <li>有结果才报百分比，并把分子分母一起说清楚，避免「0%」被单独引用；</li>
 *   <li>连应服剂次都没有时，说「没有可判定的服药结果」，不说「0 次」。</li>
 * </ul>
 */
public final class AdherenceNarrative {

    private AdherenceNarrative() {
    }

    /** 是否到了可以谈依从率的程度：至少要有一条明确结果（已确认或漏服） */
    public static boolean rateReliable(MedicationMetrics.Snapshot snapshot) {
        // 判据只留一份，放在 MedicationMetrics：这里再写 known()>0，口径迟早会分叉
        return snapshot != null && snapshot.hasEvidence();
    }

    /** 对话里用的依从率；不可靠时返回 null，调用方不得再拿 0 去拼句子 */
    public static Double rateOrNull(MedicationMetrics.Snapshot snapshot) {
        return snapshot == null ? null : snapshot.rateOrNull();
    }

    /**
     * 一句话说清现状。
     *
     * @param snapshot 口径快照
     * @param days     统计窗口天数，仅用于文案
     */
    public static String summary(MedicationMetrics.Snapshot snapshot, int days) {
        if (snapshot == null) {
            return "没有拿到服药统计";
        }
        // 连计划都没有，才是"应服 0 剂"；有应服剂次但没结果属于下面那种情况
        if (snapshot.due() <= 0 && snapshot.known() <= 0) {
            return "近 " + days + " 天没有可判定的服药结果（应服 0 剂）";
        }
        if (!rateReliable(snapshot)) {
            StringBuilder text = new StringBuilder("近 ").append(days).append(" 天应服 ")
                    .append(snapshot.due()).append(" 剂，目前还没有任何确认或漏服记录");
            if (snapshot.unknown() > 0) {
                text.append("（").append(snapshot.unknown()).append(" 条待补确认）");
            }
            // 这句话必须留着：模型看到 0 会自行补一个百分比，明说「不算」才拦得住
            text.append("；没有结果就不算依从率，不是 0%");
            return text.toString();
        }
        StringBuilder text = new StringBuilder("近 ").append(days).append(" 天应服 ")
                .append(snapshot.due()).append(" 剂，已确认 ").append(snapshot.confirmed())
                .append(" 剂，依从率 ").append(snapshot.roundedRate()).append("%")
                .append("（").append(snapshot.confirmed()).append("÷")
                .append(snapshot.denominator()).append("）")
                .append("，其中疑似漏服 ").append(snapshot.suspected())
                .append(" 次、严重漏服 ").append(snapshot.severe())
                .append(" 次、待确认 ").append(snapshot.pending())
                .append(" 条、需关注 ").append(snapshot.alert()).append(" 条");
        if (snapshot.unknown() > 0) {
            text.append("（另有 ").append(snapshot.unknown()).append(" 条结果未知，未计入依从率）");
        }
        return text.toString();
    }
}
