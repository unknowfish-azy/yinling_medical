package com.example.ylysh.ml;

import com.example.ylysh.entity.VoiceRecord;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从历史用药记录中构造训练样本与推理特征。
 * <p>
 * 标签定义：status=3（已确认）记为 0，status=6/7（疑似/严重漏服）记为 1；
 * 待确认、需关注、失败等状态不参与训练，避免把"未知"当成"未漏服"。
 * 每条样本的特征只回看该时间点之前的历史，杜绝未来信息泄漏。
 */
@Component
public class RiskFeatureExtractor {

    private static final int STATUS_PENDING = 0;
    private static final int STATUS_CONFIRMED = 3;
    private static final int STATUS_ALERT = 5;
    private static final int STATUS_SUSPECTED = 6;
    private static final int STATUS_SEVERE = 7;

    /** 无历史可参考时的先验漏服率 */
    private static final double PRIOR_MISSED = 0.15;

    /**
     * 单老人的全部训练样本，按时间升序返回。
     */
    public List<RiskSample> extract(List<VoiceRecord> records) {
        List<RiskSample> samples = new ArrayList<>();
        if (records == null || records.isEmpty()) {
            return samples;
        }
        List<VoiceRecord> sorted = records.stream()
                .filter(record -> record.getCreatedAt() != null)
                .sorted(Comparator.comparing(VoiceRecord::getCreatedAt))
                .toList();

        for (int i = 0; i < sorted.size(); i++) {
            VoiceRecord current = sorted.get(i);
            Integer status = current.getStatus();
            int label;
            if (Integer.valueOf(STATUS_CONFIRMED).equals(status)) {
                label = 0;
            } else if (Integer.valueOf(STATUS_SUSPECTED).equals(status)
                    || Integer.valueOf(STATUS_SEVERE).equals(status)) {
                label = 1;
            } else {
                // 状态未知的记录只作为后续样本的历史，不产生标签
                continue;
            }
            List<VoiceRecord> prior = sorted.subList(0, i);
            samples.add(new RiskSample(current.getElderId(), current.getCreatedAt(),
                    features(prior, current.getCreatedAt(), current.getPlanId()), label));
        }
        return samples;
    }

    /**
     * 多老人批量抽取，按老人分组后各自按时间回看。
     */
    public List<RiskSample> extractAll(Map<Long, List<VoiceRecord>> recordsByElder) {
        List<RiskSample> all = new ArrayList<>();
        if (recordsByElder == null) {
            return all;
        }
        recordsByElder.values().forEach(records -> all.addAll(extract(records)));
        return all;
    }

    /**
     * 计算某个时间点的特征。
     *
     * @param prior 该时间点之前的全部历史记录（不要求已排序）
     * @param at    目标服药时间
     */
    public RiskFeatures features(List<VoiceRecord> prior, LocalDateTime at) {
        return features(prior, at, null);
    }

    /**
     * 计算某个时间点的特征。
     *
     * @param prior  该时间点之前的全部历史记录（不要求已排序）
     * @param at     目标服药时间
     * @param planId 目标用药计划ID，用于统计同药品的历史漏服率；可为空
     */
    public RiskFeatures features(List<VoiceRecord> prior, LocalDateTime at, Long planId) {
        List<VoiceRecord> safePrior = prior == null ? List.of() : prior;
        LocalDateTime day3 = at.minusDays(3);
        LocalDateTime day7 = at.minusDays(7);
        LocalDateTime day14 = at.minusDays(14);
        LocalDateTime last24h = at.minusHours(24);

        List<VoiceRecord> window7 = new ArrayList<>();
        List<VoiceRecord> window14 = new ArrayList<>();
        int pendingBefore = 0;
        for (VoiceRecord record : safePrior) {
            LocalDateTime time = record.getCreatedAt();
            if (time == null) {
                continue;
            }
            if (!time.isBefore(day14)) {
                window14.add(record);
            }
            if (!time.isBefore(day7)) {
                window7.add(record);
            }
            if (Integer.valueOf(STATUS_PENDING).equals(record.getStatus())
                    && !time.isBefore(last24h)) {
                pendingBefore++;
            }
        }

        long confirmed7 = count(window7, STATUS_CONFIRMED);
        long missed7 = count(window7, STATUS_SUSPECTED) + count(window7, STATUS_SEVERE);
        long alert7 = count(window7, STATUS_ALERT);
        long confirmed14 = count(window14, STATUS_CONFIRMED);
        long missed14 = count(window14, STATUS_SUSPECTED) + count(window14, STATUS_SEVERE);
        long confirmed3 = window14.stream()
                .filter(record -> !record.getCreatedAt().isBefore(day3))
                .filter(record -> Integer.valueOf(STATUS_CONFIRMED).equals(record.getStatus()))
                .count();
        long missed3 = window14.stream()
                .filter(record -> !record.getCreatedAt().isBefore(day3))
                .filter(record -> Integer.valueOf(STATUS_SUSPECTED).equals(record.getStatus())
                        || Integer.valueOf(STATUS_SEVERE).equals(record.getStatus()))
                .count();

        long known7 = confirmed7 + missed7;
        long known14 = confirmed14 + missed14;
        long known3 = confirmed3 + missed3;
        double missRate7 = known7 == 0 ? PRIOR_MISSED : missed7 * 1.0 / known7;
        double missRate14 = known14 == 0 ? PRIOR_MISSED : missed14 * 1.0 / known14;
        double missRate3 = known3 == 0 ? PRIOR_MISSED : missed3 * 1.0 / known3;

        // 同一时段（每 4 小时一个桶）的历史漏服率：老人可能长期漏掉某一顿
        int slotBucket = at.getHour() / 4;
        long slotKnown = 0;
        long slotMissed = 0;
        // 同一药品（计划）的历史漏服率：某一种药可能更容易被忘记
        long planKnown = 0;
        long planMissed = 0;
        for (VoiceRecord record : window14) {
            Integer status = record.getStatus();
            if (!Integer.valueOf(STATUS_CONFIRMED).equals(status)
                    && !Integer.valueOf(STATUS_SUSPECTED).equals(status)
                    && !Integer.valueOf(STATUS_SEVERE).equals(status)) {
                continue;
            }
            boolean missed = Integer.valueOf(STATUS_SUSPECTED).equals(status)
                    || Integer.valueOf(STATUS_SEVERE).equals(status);
            if (record.getCreatedAt().getHour() / 4 == slotBucket) {
                slotKnown++;
                slotMissed += missed ? 1 : 0;
            }
            if (planId != null && planId.equals(record.getPlanId())) {
                planKnown++;
                planMissed += missed ? 1 : 0;
            }
        }
        double slotMissRate = slotKnown == 0 ? PRIOR_MISSED : slotMissed * 1.0 / slotKnown;
        double planMissRate = planKnown == 0 ? PRIOR_MISSED : planMissed * 1.0 / planKnown;

        // 连续漏服：从最近一条"已知结果"往前数，遇到已确认即停止
        int streak = 0;
        for (int i = window14.size() - 1; i >= 0; i--) {
            Integer status = window14.get(i).getStatus();
            if (Integer.valueOf(STATUS_SUSPECTED).equals(status)
                    || Integer.valueOf(STATUS_SEVERE).equals(status)) {
                streak++;
            } else if (Integer.valueOf(STATUS_CONFIRMED).equals(status)) {
                break;
            }
        }

        int hour = at.getHour();
        int dayOfWeek = at.getDayOfWeek().getValue();
        return new RiskFeatures(
                clamp(missRate7), clamp(missRate14), clamp(missRate3),
                Math.min(streak, 5) / 5.0,
                Math.min(pendingBefore, 5) / 5.0,
                window7.isEmpty() ? 0 : clamp(alert7 * 1.0 / window7.size()),
                clamp(slotMissRate),
                clamp(planMissRate),
                hour >= 20 ? 1 : 0,
                hour <= 7 ? 1 : 0,
                dayOfWeek >= 6 ? 1 : 0);
    }

    /**
     * 按老人分组（用于批量训练）。
     */
    public Map<Long, List<VoiceRecord>> groupByElder(List<VoiceRecord> records) {
        Map<Long, List<VoiceRecord>> grouped = new LinkedHashMap<>();
        if (records == null) {
            return grouped;
        }
        for (VoiceRecord record : records) {
            if (record.getElderId() != null) {
                grouped.computeIfAbsent(record.getElderId(), key -> new ArrayList<>()).add(record);
            }
        }
        return grouped;
    }

    private long count(List<VoiceRecord> records, int status) {
        return records.stream().filter(record -> Integer.valueOf(status).equals(record.getStatus())).count();
    }

    private double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }
}
