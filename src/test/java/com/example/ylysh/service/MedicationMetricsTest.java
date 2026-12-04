package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 依从率口径回归：这是全系统最容易"各自算一套"的地方，必须锁死。
 * <p>
 * 三条铁律：
 * 1. 待确认/转写中/审核中/失败不进分母（否则早上刚发提醒就掉分）；
 * 2. 分母取 max(应服剂次, 已知结果剂次)；
 * 3. 分子封顶，历史补录不出现超过 100%。
 */
class MedicationMetricsTest {

    @Test
    @DisplayName("结果未知的记录不计入分母：待确认与失败不算漏服")
    void unknownStatusIsExcluded() {
        List<VoiceRecord> records = List.of(
                record(VoiceRecord.STATUS_CONFIRMED),
                record(VoiceRecord.STATUS_CONFIRMED),
                record(VoiceRecord.STATUS_CONFIRMED),
                record(VoiceRecord.STATUS_SUSPECTED),
                record(VoiceRecord.STATUS_SEVERE),
                record(VoiceRecord.STATUS_PENDING),
                record(VoiceRecord.STATUS_PENDING),
                record(VoiceRecord.STATUS_FAILED));

        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(records, 0);

        assertEquals(5, snapshot.denominator(), "分母应为已确认 3 + 漏服 2");
        assertEquals(60.0, snapshot.rate(), 0.01);
        assertEquals(5, snapshot.known());
        assertEquals(3, snapshot.unknown(), "2 条待确认 + 1 条失败都属于结果未知");
        assertTrue(snapshot.hasEvidence());
    }

    @Test
    @DisplayName("应服剂次大于已知结果时以应服剂次为分母")
    void dueDrivesDenominator() {
        List<VoiceRecord> records = List.of(
                record(VoiceRecord.STATUS_CONFIRMED),
                record(VoiceRecord.STATUS_CONFIRMED),
                record(VoiceRecord.STATUS_CONFIRMED));

        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(records, 10);

        assertEquals(10, snapshot.denominator());
        assertEquals(30.0, snapshot.rate(), 0.01, "3 / 10 应为 30%");
    }

    @Test
    @DisplayName("没有任何有效结果时返回 -1，由调用方决定是否扣分")
    void noEvidenceReturnsMinusOne() {
        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(
                List.of(record(VoiceRecord.STATUS_PENDING), record(VoiceRecord.STATUS_TRANSCRIBING)), 0);
        assertFalse(snapshot.hasEvidence());
        assertEquals(-1, snapshot.rate(), 0.01);
        assertEquals(2, snapshot.unknown());
    }

    @Test
    @DisplayName("有应服剂次但一条结果都没收到：仍是「无证据」，不得算成 0%")
    void dueWithoutOutcomeIsNotZeroPercent() {
        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(
                List.of(record(VoiceRecord.STATUS_PENDING)), 42);

        assertEquals(42, snapshot.due(), "应服剂次照常进分母");
        assertEquals(0, snapshot.known());
        assertEquals(42, snapshot.denominator());
        assertFalse(snapshot.hasEvidence(), "没有明确结果就不算有证据");
        assertEquals(-1, snapshot.rate(), 0.01, "无结果返回 -1，不能拼出「依从率 0%」");
        assertEquals(null, snapshot.rateOrNull());
    }

    @Test
    @DisplayName("台账无语音记录时：已服 36 + 漏服 2 计入同一口径，明确报出 2 次漏服")
    void ledgerOutcomesAreIncluded() {
        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(List.of(), 42, 36, 2);

        assertEquals(38, snapshot.total(), "已服 36 + 漏服 2 都是有效结果");
        assertEquals(36, snapshot.confirmed());
        assertEquals(2, snapshot.suspected(), "2 次漏服必须进入疑似漏服");
        assertEquals(2, snapshot.missed());
        assertEquals(42, snapshot.denominator());
        assertEquals(85.7, snapshot.roundedRate(), 0.01, "36 / 42 应为 85.7%");
        assertTrue(snapshot.hasEvidence(), "台账结果也是证据");

        String summary = com.example.ylysh.agent.AdherenceNarrative.summary(snapshot, 14);
        assertTrue(summary.contains("疑似漏服 2 次"), "对话摘要必须体现 2 次漏服：" + summary);
        assertTrue(summary.contains("85.7%"), "对话摘要必须给出 85.7%：" + summary);
    }

    @Test
    @DisplayName("台账计数为 0 时保持原口径，不改变语音记录结果")
    void zeroLedgerKeepsExistingMetrics() {
        List<VoiceRecord> records = List.of(record(VoiceRecord.STATUS_CONFIRMED));
        MedicationMetrics.Snapshot base = MedicationMetrics.of(records, 10);
        MedicationMetrics.Snapshot merged = MedicationMetrics.of(records, 10, 0, 0);

        assertEquals(base.total(), merged.total());
        assertEquals(base.confirmed(), merged.confirmed());
        assertEquals(base.suspected(), merged.suspected());
        assertEquals(base.rate(), merged.rate(), 0.01);
    }

    @Test
    @DisplayName("历史补录不会让依从率超过 100%")
    void rateIsCapped() {
        List<VoiceRecord> records = List.of(
                record(VoiceRecord.STATUS_CONFIRMED),
                record(VoiceRecord.STATUS_CONFIRMED),
                record(VoiceRecord.STATUS_CONFIRMED));
        MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(records, 2);
        assertEquals(100.0, snapshot.rate(), 0.01);
    }

    @Test
    @DisplayName("应服剂次：今日只算提醒时间已过的剂次，历史日期整天计入")
    void doseScheduleCountsElapsedOnly() {
        MedicationPlan morning = plan(LocalTime.of(8, 0), LocalDateTime.now().minusDays(10));
        MedicationPlan night = plan(LocalTime.of(23, 59), LocalDateTime.now().minusDays(10));

        // 今天：早上 8 点已过（若当前时间早于 8 点则两条都不算，用条件断言避免时间相关的不稳定）
        int todayDue = DoseSchedule.dueOn(List.of(morning, night), java.time.LocalDate.now());
        if (LocalTime.now().isAfter(LocalTime.of(8, 1))) {
            assertTrue(todayDue >= 1, "已过 8 点，早上那一剂应计入应服");
        }

        // 昨天：两条都应计入
        assertEquals(2, DoseSchedule.dueOn(List.of(morning, night), java.time.LocalDate.now().minusDays(1)));

        // 计划创建之前的日期不计入
        assertEquals(0, DoseSchedule.dueOn(List.of(morning),
                java.time.LocalDate.now().minusDays(30)));
    }

    private VoiceRecord record(int status) {
        VoiceRecord record = new VoiceRecord();
        record.setStatus(status);
        record.setCreatedAt(LocalDateTime.now().minusHours(1));
        return record;
    }

    private MedicationPlan plan(LocalTime time, LocalDateTime createdAt) {
        MedicationPlan plan = new MedicationPlan();
        plan.setRemindTime(time);
        plan.setCreatedAt(createdAt);
        plan.setStatus(MedicationPlan.STATUS_ENABLED);
        return plan;
    }
}
