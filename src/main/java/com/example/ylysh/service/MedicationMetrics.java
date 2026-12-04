package com.example.ylysh.service;

import com.example.ylysh.entity.VoiceRecord;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用药依从口径的唯一实现：所有页面、工具、评分、报告都从这里取数，避免出现"三个依从率"。
 * <p>
 * 关键约定（旧实现的分母错误就在这里）：
 * <ul>
 *   <li>{@code 待确认(0) / 转写中(1) / 审核中(2) / 失败(4)} 属于「结果未知」，
 *       <b>不计入分母</b>——否则早上刚发出的提醒会立刻把依从率拉低，
 *       系统自己的识别失败也会被算成老人漏服；</li>
 *   <li>分母取 {@code max(应服剂次, 已知结果剂次)}：应服剂次解决"没提醒就没记录"的低估，
 *       已知结果剂次兜住"计划已删除但历史记录仍在"的场景；</li>
 *   <li>分子只算 {@code 已确认(3)}，并封顶为分母，避免历史补录导致超过 100%。</li>
 * </ul>
 */
public final class MedicationMetrics {

    private MedicationMetrics() {
    }

    /**
     * 一次口径快照。字段全部为原始计数，派生值用方法计算，便于前后端各自展示。
     */
    public record Snapshot(int total, int confirmed, int suspected, int severe,
                           int pending, int inProgress, int failed, int alert, int due) {

        /** 有明确结果的记录（已确认 + 漏服），不含"未知" */
        public int known() {
            return confirmed + suspected + severe;
        }

        /** 漏服剂次（疑似 + 严重） */
        public int missed() {
            return suspected + severe;
        }

        /** 依从率分母：应服剂次与已知结果剂次取大 */
        public int denominator() {
            return Math.max(due, known());
        }

        /**
         * 是否有可用于判断的<b>结果</b>：至少要有一条明确结果（已确认或漏服）。
         * <p>
         * 这里曾经写成 {@code denominator() > 0}，等于把"有计划"当成了"有证据"：
         * 应服 42 剂、一条记录都没收到的老人，会得到一个 0% 的依从率，
         * 于是报告页、看板、风险雷达同时把一个"没确认"说成了"没吃药"。
         * 应服剂次只决定分母多大，能不能给百分比由已知结果决定。
         */
        public boolean hasEvidence() {
            return known() > 0;
        }

        /**
         * 依从率（0~100）；没有任何明确结果时返回 -1，由调用方决定展示"暂无数据"还是不扣分。
         * <p>
         * 无结果时返回 -1 而不是 0，是为了让"漏了这层判断"直接暴露成 -1 或"暂无数据"，
         * 而不是悄悄变成一句"依从率 0%"。需要直接展示的地方用 {@link #rateOrNull()}。
         */
        public double rate() {
            if (!hasEvidence()) {
                return -1;
            }
            return Math.min(100.0, confirmed * 100.0 / denominator());
        }

        /** 可直接给界面/对话用的依从率；不可靠时返回 null，避免调用方再写一遍判断 */
        public Double rateOrNull() {
            double value = rate();
            return value < 0 ? null : Math.round(value * 10) / 10.0;
        }

        /** 保留一位小数的依从率；无数据时同样返回 -1 */
        public double roundedRate() {
            double value = rate();
            return value < 0 ? -1 : Math.round(value * 10) / 10.0;
        }

        /** 结果未知的条数（待确认 + 转写/审核中 + 失败），用于"数据待补"提示 */
        public int unknown() {
            return pending + inProgress + failed;
        }
    }

    /**
     * 按「应服剂次」口径统计。
     *
     * @param records 统计窗口内的服药记录
     * @param due     同一窗口的应服剂次（由 {@link DoseSchedule} 计算）
     */
    public static Snapshot of(Collection<VoiceRecord> records, int due) {
        List<VoiceRecord> safe = records == null ? List.of() : List.copyOf(records);
        int confirmed = 0;
        int suspected = 0;
        int severe = 0;
        int pending = 0;
        int inProgress = 0;
        int failed = 0;
        int alert = 0;
        for (VoiceRecord record : safe) {
            Integer status = record.getStatus();
            if (status == null) {
                continue;
            }
            switch (status) {
                case VoiceRecord.STATUS_CONFIRMED -> confirmed++;
                case VoiceRecord.STATUS_SUSPECTED -> suspected++;
                case VoiceRecord.STATUS_SEVERE -> severe++;
                case VoiceRecord.STATUS_PENDING -> pending++;
                case VoiceRecord.STATUS_TRANSCRIBING, VoiceRecord.STATUS_REVIEWING -> inProgress++;
                case VoiceRecord.STATUS_FAILED -> failed++;
                case VoiceRecord.STATUS_ALERT -> alert++;
                default -> {
                    // 未知状态不计入任何口径，避免脏数据污染分母
                }
            }
        }
        return new Snapshot(safe.size(), confirmed, suspected, severe, pending, inProgress, failed,
                alert, Math.max(due, 0));
    }

    /**
     * 把「剂量台账」中未关联语音记录的结果并入同一口径。
     * <p>
     * 语音记录不是唯一的事实来源：家属在用药日历里手动确认、或系统按时间窗判定漏服时，
     * {@code dose_task} 已经有 TAKEN/MISSED 结果，但可能没有对应的 {@code VoiceRecord}。
     * 旧实现只数语音记录，导致「台账里明明有 2 次漏服，对话却回答无漏服记录」。
     * <p>
     * 只接收 <b>recordId 为空</b> 的台账计数，已关联语音记录的剂次不重复计算。
     *
     * @param records      统计窗口内的服药语音记录
     * @param due          同一窗口的应服剂次
     * @param ledgerTaken  台账中无语音记录的已服剂次
     * @param ledgerMissed 台账中无语音记录的漏服剂次
     */
    public static Snapshot of(Collection<VoiceRecord> records, int due,
                              int ledgerTaken, int ledgerMissed) {
        Snapshot base = of(records, due);
        int taken = Math.max(0, ledgerTaken);
        int missed = Math.max(0, ledgerMissed);
        if (taken == 0 && missed == 0) {
            return base;
        }
        return new Snapshot(base.total() + taken + missed,
                base.confirmed() + taken,
                base.suspected() + missed,
                base.severe(),
                base.pending(),
                base.inProgress(),
                base.failed(),
                base.alert(),
                base.due());
    }

    /**
     * 没有计划信息时的降级口径：分母只用已知结果，至少不会把"未知"当成"没吃"。
     */
    public static Snapshot of(Collection<VoiceRecord> records) {
        return of(records, 0);
    }

    /**
     * 只保留窗口内的记录（按创建时间过滤）。
     */
    public static List<VoiceRecord> window(Collection<VoiceRecord> records, LocalDateTime from) {
        if (records == null) {
            return List.of();
        }
        if (from == null) {
            return List.copyOf(records);
        }
        return records.stream()
                .filter(record -> record.getCreatedAt() != null && !record.getCreatedAt().isBefore(from))
                .toList();
    }

    /**
     * 供接口返回的口径说明，避免前端与文档各写一套解释。
     */
    public static Map<String, Object> explain(Snapshot snapshot) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("denominator", snapshot.denominator());
        data.put("due", snapshot.due());
        data.put("known", snapshot.known());
        data.put("unknown", snapshot.unknown());
        data.put("rule", "依从率 = 已确认剂次 ÷ max(应服剂次, 已知结果剂次)；"
                + "待确认/转写中/审核中/失败不计入分母；"
                + "剂量台账中未关联语音记录的已服/漏服同样计入分子");
        return data;
    }
}
