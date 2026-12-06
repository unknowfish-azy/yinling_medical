package com.example.ylysh.ml;

import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.VoiceRecord;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 从历史用药记录 + 设备事件中构造训练样本与推理特征。
 * <p>
 * 标签定义：status=3（已确认）记为 0，status=6/7（疑似/严重漏服）记为 1；
 * 待确认、需关注、失败等状态不参与训练，避免把"未知"当成"未漏服"。
 * 每条样本的特征只回看该时间点之前的历史，杜绝未来信息泄漏。
 * <p>
 * 特征集 v2 起同时使用三个模态：
 * <ol>
 *   <li>语音/行为：漏服率、不适表达、时段（沿用原 11 维）；</li>
 *   <li>设备：心率异常、跌倒、夜间开盒（{@link IotEvent}，按事件时间回看）；</li>
 *   <li>图像：照片取证核验不一致率（{@link VoiceRecord#getPhotoVerifyStatus()}）。</li>
 * </ol>
 * 没有对应数据时该维取 0，表示"这一维没有证据"，不是"低风险"。
 */
@Component
public class RiskFeatureExtractor {

    /** 无历史可参考时的先验漏服率 */
    private static final double PRIOR_MISSED = 0.15;

    /** 夜间定义：22:00 - 06:00，与 RiskScoringService 的夜间外出口径保持一致 */
    private static final int NIGHT_START_HOUR = 22;
    private static final int NIGHT_END_HOUR = 6;

    /** 设备特征的分母：心率异常 5 次、跌倒 2 次、夜间开盒 5 次即认为该维"满"，再高不额外加分 */
    private static final int HEART_CAP = 5;
    private static final int FALL_CAP = 2;
    private static final int NIGHT_BOX_CAP = 5;

    /**
     * 单老人的全部训练样本，按时间升序返回（不含设备维度，等价于"没有设备数据"）。
     */
    public List<RiskSample> extract(List<VoiceRecord> records) {
        return extract(records, List.of());
    }

    /**
     * 单老人的全部训练样本，按时间升序返回。
     *
     * @param records 该老人的全部历史记录
     * @param iot     该老人的设备事件（可跨整个训练窗口，内部按样本时间截断）
     */
    public List<RiskSample> extract(List<VoiceRecord> records, List<IotEvent> iot) {
        List<RiskSample> samples = new ArrayList<>();
        if (records == null || records.isEmpty()) {
            return samples;
        }
        List<VoiceRecord> sorted = records.stream()
                .filter(record -> record.getCreatedAt() != null)
                .sorted(Comparator.comparing(VoiceRecord::getCreatedAt))
                .toList();
        List<IotEvent> safeIot = iot == null ? List.of() : iot;

        for (int i = 0; i < sorted.size(); i++) {
            VoiceRecord current = sorted.get(i);
            Integer status = current.getStatus();
            int label;
            if (Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(status)) {
                label = 0;
            } else if (Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(status)
                    || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(status)) {
                label = 1;
            } else {
                // 状态未知的记录只作为后续样本的历史，不产生标签
                continue;
            }
            List<VoiceRecord> prior = sorted.subList(0, i);
            samples.add(new RiskSample(current.getElderId(), current.getCreatedAt(),
                    features(prior, current.getCreatedAt(), current.getPlanId(), safeIot), label));
        }
        return samples;
    }

    /**
     * 多老人批量抽取，按老人分组后各自按时间回看（不含设备维度）。
     */
    public List<RiskSample> extractAll(Map<Long, List<VoiceRecord>> recordsByElder) {
        return extractAll(recordsByElder, Map.of());
    }

    /**
     * 多老人批量抽取，按老人分组后各自按时间回看，并各自带上该老人的设备事件。
     *
     * @param recordsByElder 老人ID → 历史记录
     * @param iotByElder     老人ID → 设备事件；缺失的老人按"无设备数据"处理
     */
    public List<RiskSample> extractAll(Map<Long, List<VoiceRecord>> recordsByElder,
                                       Map<Long, List<IotEvent>> iotByElder) {
        List<RiskSample> all = new ArrayList<>();
        if (recordsByElder == null) {
            return all;
        }
        Map<Long, List<IotEvent>> safeIot = iotByElder == null ? Map.of() : iotByElder;
        recordsByElder.forEach((elderId, records) ->
                all.addAll(extract(records, safeIot.getOrDefault(elderId, List.of()))));
        return all;
    }

    /**
     * 计算某个时间点的特征（不含设备维度）。
     *
     * @param prior 该时间点之前的全部历史记录（不要求已排序）
     * @param at    目标服药时间
     */
    public RiskFeatures features(List<VoiceRecord> prior, LocalDateTime at) {
        return features(prior, at, null, List.of());
    }

    /**
     * 计算某个时间点的特征（不含设备维度）。
     *
     * @param prior  该时间点之前的全部历史记录（不要求已排序）
     * @param at     目标服药时间
     * @param planId 目标用药计划ID，用于统计同药品的历史漏服率；可为空
     */
    public RiskFeatures features(List<VoiceRecord> prior, LocalDateTime at, Long planId) {
        return features(prior, at, planId, List.of());
    }

    /**
     * 计算某个时间点的特征（v2，含设备与图像模态）。
     *
     * @param prior  该时间点之前的全部历史记录（不要求已排序）
     * @param at     目标服药时间
     * @param planId 目标用药计划ID，用于统计同药品的历史漏服率；可为空
     * @param iot    该老人的设备事件，内部只取 {@code at} 之前 7 天的部分
     */
    public RiskFeatures features(List<VoiceRecord> prior, LocalDateTime at, Long planId,
                                 List<IotEvent> iot) {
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
            if (Integer.valueOf(VoiceRecord.STATUS_PENDING).equals(record.getStatus())
                    && !time.isBefore(last24h)) {
                pendingBefore++;
            }
        }

        // OPT-03：把原先 6 次 stream/遍历合并为对 window14 的单次遍历，口径保持不变
        // （window7 是 window14 中 >= day7 的子集，故 7 日计数在单次遍历内一并完成；
        //   alertRate 的分母仍使用 window7.size()）
        long confirmed7 = 0;
        long missed7 = 0;
        long alert7 = 0;
        long confirmed14 = 0;
        long missed14 = 0;
        long confirmed3 = 0;
        long missed3 = 0;
        for (VoiceRecord record : window14) {
            Integer status = record.getStatus();
            boolean confirmed = Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(status);
            boolean missed = Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(status)
                    || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(status);
            if (confirmed) {
                confirmed14++;
            }
            if (missed) {
                missed14++;
            }
            if (!record.getCreatedAt().isBefore(day3)) {
                if (confirmed) {
                    confirmed3++;
                }
                if (missed) {
                    missed3++;
                }
            }
            if (!record.getCreatedAt().isBefore(day7)) {
                if (confirmed) {
                    confirmed7++;
                }
                if (missed) {
                    missed7++;
                }
                if (Integer.valueOf(VoiceRecord.STATUS_ALERT).equals(status)) {
                    alert7++;
                }
            }
        }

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
        // 照片取证：只统计"核验过"的记录，未拍照的既不算一致也不算不一致
        long photoVerified = 0;
        long photoMismatch = 0;
        for (VoiceRecord record : window14) {
            Integer status = record.getStatus();
            String verify = record.getPhotoVerifyStatus();
            if ("matched".equals(verify)) {
                photoVerified++;
            } else if ("mismatch".equals(verify)) {
                photoVerified++;
                photoMismatch++;
            }
            if (!Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(status)
                    && !Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(status)
                    && !Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(status)) {
                continue;
            }
            boolean missed = Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(status)
                    || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(status);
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
        // 没有核验记录时取 0 而不是先验：缺照片只是"没有证据"，不能当成"一致"
        double photoMismatchRate = photoVerified == 0 ? 0 : photoMismatch * 1.0 / photoVerified;

        // 连续漏服：从最近一条"已知结果"往前数，遇到已确认即停止
        int streak = 0;
        for (int i = window14.size() - 1; i >= 0; i--) {
            Integer status = window14.get(i).getStatus();
            if (Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(status)
                    || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(status)) {
                streak++;
            } else if (Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(status)) {
                break;
            }
        }

        IotCounts iotCounts = countIot(iot, day7, at);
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
                dayOfWeek >= 6 ? 1 : 0,
                Math.min(iotCounts.heart(), HEART_CAP) * 1.0 / HEART_CAP,
                Math.min(iotCounts.falls(), FALL_CAP) * 1.0 / FALL_CAP,
                Math.min(iotCounts.nightBox(), NIGHT_BOX_CAP) * 1.0 / NIGHT_BOX_CAP,
                clamp(photoMismatchRate));
    }

    /**
     * 统计 {@code [from, at)} 窗口内的设备事件。
     * <p>
     * 事件类型用宽松匹配：设备上报可能是 {@code heart_rate} / {@code HEART_RATE}，
     * 人工补录的 SOS 文本（"SOS 一键呼救（演示）"）不会被算成任何一维。
     */
    private IotCounts countIot(List<IotEvent> events, LocalDateTime from, LocalDateTime at) {
        if (events == null || events.isEmpty()) {
            return IotCounts.EMPTY;
        }
        int heart = 0;
        int falls = 0;
        int nightBox = 0;
        for (IotEvent event : events) {
            LocalDateTime time = event.getCreateTime();
            if (time == null || time.isBefore(from) || !time.isBefore(at)) {
                continue;
            }
            String type = event.getEventType() == null ? "" : event.getEventType().trim().toLowerCase(Locale.ROOT);
            if (type.contains("heart")) {
                String level = event.getLevel() == null ? "" : event.getLevel().toLowerCase(Locale.ROOT);
                if (!"normal".equals(level)) {
                    heart++;
                }
            } else if (type.contains("fall")) {
                falls++;
            } else if (type.contains("box_open") || type.contains("box-open")) {
                int hour = time.getHour();
                if (hour >= NIGHT_START_HOUR || hour < NIGHT_END_HOUR) {
                    nightBox++;
                }
            }
        }
        return new IotCounts(heart, falls, nightBox);
    }

    private record IotCounts(int heart, int falls, int nightBox) {
        static final IotCounts EMPTY = new IotCounts(0, 0, 0);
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

    /** 设备事件按老人分组 */
    public Map<Long, List<IotEvent>> groupIotByElder(List<IotEvent> events) {
        Map<Long, List<IotEvent>> grouped = new LinkedHashMap<>();
        if (events == null) {
            return grouped;
        }
        for (IotEvent event : events) {
            if (event.getElderId() != null) {
                grouped.computeIfAbsent(event.getElderId(), key -> new ArrayList<>()).add(event);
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
