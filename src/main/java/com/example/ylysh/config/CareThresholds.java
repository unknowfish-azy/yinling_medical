package com.example.ylysh.config;

import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 照护业务的阈值集中配置。
 * <p>
 * 此前这些阈值（预警分、漏服超时、照片核验相似度、语义召回下限）散落在各 Service 的
 * {@code static final} 常量里，改成配置项后，社区可以按人群调整，答辩时也能说明
 * "阈值不是写死在一次实验里的数字"。
 * <p>
 * 默认值与历史行为保持一致，不配置时表现不变。
 */
@Getter
@Component
public class CareThresholds {

    /** 主动巡检：风险分达到该值即生成预警 */
    @Value("${care.alert.score-threshold:40}")
    private int alertScoreThreshold;

    /** 主动巡检：近 14 天漏服次数达到该值也预警 */
    @Value("${care.alert.missed-threshold:3}")
    private int alertMissedThreshold;

    /** 主动巡检：近 7 天出现漏服的天数达到该值也预警（连续漏服） */
    @Value("${care.alert.missed-days-threshold:2}")
    private int alertMissedDaysThreshold;

    /** 主动巡检：设备离线是否触发预警 */
    @Value("${care.alert.device-offline:true}")
    private boolean alertDeviceOffline;

    /** 主动巡检：药品可用天数低于该值触发库存预警 */
    @Value("${care.alert.stock-days:3}")
    private int alertStockDays;

    /** 主动巡检：连续血压/血糖偏高的天数阈值 */
    @Value("${care.alert.vital-high-days:2}")
    private int alertVitalHighDays;

    /** 主动巡检：收缩压预警线 */
    @Value("${care.alert.vital-systolic:160}")
    private int alertVitalSystolic;

    /** 主动巡检：血糖预警线（mmol/L） */
    @Value("${care.alert.vital-glucose:11.1}")
    private double alertVitalGlucose;

    /** 主动巡检：复诊前提醒天数，只作为建议不单独触发预警 */
    @Value("${care.alert.followup-days:3}")
    private int alertFollowupDays;

    /** 漏服判定：L2 常规药物的疑似漏服分钟数 */
    @Value("${care.missed.suspected-minutes:15}")
    private int suspectedMinutes;

    /** 漏服判定：L2 常规药物的严重漏服分钟数 */
    @Value("${care.missed.severe-minutes:30}")
    private int severeMinutes;

    /** L1 关键药物（抗凝/降糖/抗癫痫/心血管）的疑似漏服分钟数 */
    @Value("${care.missed.critical-suspected-minutes:10}")
    private int criticalSuspectedMinutes;

    /** L1 关键药物的严重漏服分钟数 */
    @Value("${care.missed.critical-severe-minutes:20}")
    private int criticalSevereMinutes;

    /** L3 低风险药物（维生素、保健类）的疑似漏服分钟数 */
    @Value("${care.missed.routine-suspected-minutes:60}")
    private int routineSuspectedMinutes;

    /** L3 低风险药物的严重漏服分钟数 */
    @Value("${care.missed.routine-severe-minutes:120}")
    private int routineSevereMinutes;

    /** 照片核验：药名相似度达到该值判为一致 */
    @Value("${care.photo.match-threshold:0.62}")
    private double photoMatchThreshold;

    /** 照片核验：药名相似度达到该值判为需人工复核 */
    @Value("${care.photo.review-threshold:0.38}")
    private double photoReviewThreshold;

    /** 知识库：语义召回的最低余弦相似度 */
    @Value("${care.knowledge.semantic-min:0.35}")
    private double knowledgeSemanticMin;

    /** 工具结果缓存秒数：同一老人在该时间内重复问同一问题不重复计算 */
    @Value("${care.agent.tool-cache-seconds:60}")
    private int toolCacheSeconds;

    /**
     * 单次下发给大模型的工具上限。
     * <p>
     * 工具规模已接近一百个，全量下发会让提示词膨胀、模型更容易选错或漏调。
     * 默认收窄到 12 个：意图规划命中的工具始终保留，其余按问题相关度排序；
     * 配置为 0 可关闭裁剪，回到历史全量行为。
     */
    @Value("${care.agent.max-tools-per-call:12}")
    private int maxToolsPerCall;

    /**
     * 意图明确时是否仍让大模型走 Function Calling。
     * <p>
     * 历史行为是「意图明确 → 本地先取数，模型只组织语言」，好处是省 token、不被模型带偏；
     * 代价是本地词表没覆盖的说法（「药都还剩下多少」）会让模型完全失去查数据的机会。
     * 打开后模型仍以本地规划的必选工具为底，可以自行追加同域工具；
     * 若一个必选工具都没调用，本轮答复会被丢弃并退回本地规则引擎。
     */
    @Value("${care.agent.llm-allow-extra-tools:true}")
    private boolean llmAllowExtraTools;

    /**
     * 按药物关键性返回漏服判定的两个阈值（分钟）。
     *
     * @param criticality L1 / L2 / L3，未知按 L2 处理
     * @return [疑似阈值, 严重阈值]
     */
    public int[] missedMinutes(String criticality) {
        if ("L1".equalsIgnoreCase(criticality)) {
            return new int[]{criticalSuspectedMinutes, criticalSevereMinutes};
        }
        if ("L3".equalsIgnoreCase(criticality)) {
            return new int[]{routineSuspectedMinutes, routineSevereMinutes};
        }
        return new int[]{suspectedMinutes, severeMinutes};
    }
}
