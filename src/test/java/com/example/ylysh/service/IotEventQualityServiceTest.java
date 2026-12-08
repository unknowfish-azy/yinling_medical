package com.example.ylysh.service;

import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.service.IotEventQualityService.Finding;
import com.example.ylysh.service.IotEventQualityService.Issue;
import com.example.ylysh.service.IotEventQualityService.QualityReport;
import com.example.ylysh.service.IotEventQualityService.Rules;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 设备事件数据质量检测：覆盖正常、边界、异常三类场景。
 * <p>
 * 对齐任务 11 验收：缺失 / 乱序 / 重复事件有测试。
 */
class IotEventQualityServiceTest {

    private final IotEventQualityService service = new IotEventQualityService();

    /** 期望间隔 5 分钟、乱序容差 30 秒、重复窗 60 秒、陈旧阈值 30 分钟。 */
    private static Rules rules() {
        return new Rules(Duration.ofMinutes(5), Duration.ofSeconds(30),
                Duration.ofSeconds(60), Duration.ofMinutes(30));
    }

    private static IotEvent event(String fingerprint, LocalDateTime time) {
        IotEvent item = new IotEvent();
        item.setDeviceSn("SN-001");
        item.setFingerprint(fingerprint);
        item.setCreateTime(time);
        return item;
    }

    @Test
    @DisplayName("正常：有序等间隔序列应判为健康")
    void shouldPassOrderedPeriodicEvents() {
        LocalDateTime base = LocalDateTime.now().minusMinutes(20);
        List<IotEvent> events = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            events.add(event("fp-" + i, base.plusMinutes(i * 5L)));
        }

        QualityReport report = service.assess("SN-001", events, rules());

        assertTrue(report.healthy());
        assertEquals(0, report.findings().size());
        assertEquals(0, report.recommendedActions().size());
    }

    @Test
    @DisplayName("边界：间隔恰好等于期望间隔不记缺失")
    void shouldNotFlagExactIntervalGap() {
        LocalDateTime base = LocalDateTime.now().minusMinutes(10);
        List<IotEvent> events = List.of(
                event("a", base),
                event("b", base.plusMinutes(5)));

        QualityReport report = service.assess("SN-001", events, rules());

        assertEquals(0, report.missingCount());
        assertTrue(report.healthy());
    }

    @Test
    @DisplayName("边界：乱序恰好在容差内不记乱序")
    void shouldNotFlagInToleranceDisorder() {
        LocalDateTime base = LocalDateTime.now().minusMinutes(10);
        List<IotEvent> events = List.of(
                event("a", base),
                event("b", base.minusSeconds(30)));

        QualityReport report = service.assess("SN-001", events, rules());

        assertEquals(0, report.outOfOrderCount());
    }

    @Test
    @DisplayName("异常：null / 空列表应健康且不抛错")
    void shouldHandleNullAndEmpty() {
        assertTrue(service.assess("SN-001", null, rules()).healthy());
        assertTrue(service.assess("SN-001", List.of(), rules()).healthy());
    }

    @Test
    @DisplayName("异常：时间戳为 null 的事件跳过时间判定")
    void shouldSkipNullTimestamps() {
        List<IotEvent> events = new ArrayList<>();
        events.add(event("a", null));
        events.add(event("b", LocalDateTime.now().minusMinutes(2)));

        QualityReport report = service.assess("SN-001", events, rules());

        assertEquals(0, report.outOfOrderCount());
        assertEquals(0, report.missingCount());
    }

    @Test
    @DisplayName("异常：非法规则参数必须拒绝")
    void shouldRejectInvalidRules() {
        assertThrows(IllegalArgumentException.class,
                () -> new Rules(Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new Rules(Duration.ofMinutes(5), Duration.ofSeconds(-1),
                        Duration.ZERO, Duration.ZERO));
    }

    @Test
    @DisplayName("重复：canonicalId 非空应记 DUPLICATE")
    void shouldFlagCanonicalDuplicate() {
        LocalDateTime base = LocalDateTime.now().minusMinutes(6);
        IotEvent merged = event("fp-x", base);
        merged.setCanonicalId(1L);
        List<IotEvent> events = List.of(merged, event("fp-y", base.plusMinutes(5)));

        QualityReport report = service.assess("SN-001", events, rules());

        assertFalse(report.healthy());
        assertEquals(1, report.duplicateCount());
        assertEquals(Issue.DUPLICATE, report.findings().get(0).issue());
        assertTrue(report.recommendedActions().contains(IotEventQualityService.ACTION_DEDUPE));
    }

    @Test
    @DisplayName("乱序：时间回退超过容差应记 OUT_OF_ORDER")
    void shouldFlagOutOfOrder() {
        LocalDateTime base = LocalDateTime.now().minusMinutes(10);
        List<IotEvent> events = List.of(
                event("a", base),
                event("b", base.minusMinutes(2)));

        QualityReport report = service.assess("SN-001", events, rules());

        assertEquals(1, report.outOfOrderCount());
        assertEquals(Issue.OUT_OF_ORDER, report.findings().get(0).issue());
    }

    @Test
    @DisplayName("缺失：大间隔应记 MISSING 并建议补拉")
    void shouldFlagMissingAndRecommendRepull() {
        LocalDateTime base = LocalDateTime.now().minusMinutes(40);
        List<IotEvent> events = List.of(
                event("a", base),
                event("b", base.plusMinutes(20)));

        QualityReport report = service.assess("SN-001", events, rules());

        assertTrue(report.missingCount() >= 2, "20 分钟间隔按 5 分钟粒度应至少缺 2 条");
        assertTrue(report.findings().stream()
                .anyMatch(finding -> finding.issue() == Issue.MISSING));
        assertTrue(report.recommendedActions().contains(IotEventQualityService.ACTION_REPULL));
    }

    @Test
    @DisplayName("陈旧：长时间无上报应记 MISSING 并建议告警，而非健康异常")
    void shouldFlagStaleAsMissingNotAnomaly() {
        LocalDateTime base = LocalDateTime.now().minusHours(2);
        List<IotEvent> events = List.of(event("a", base));

        QualityReport report = service.assess("SN-001", events, rules());

        assertFalse(report.healthy());
        assertTrue(report.recommendedActions().contains(IotEventQualityService.ACTION_ALERT));
        assertTrue(report.findings().stream()
                .anyMatch(finding -> finding.issue() == Issue.MISSING));
    }

    @Test
    @DisplayName("混合：重复 + 乱序 + 缺失同时给出全部动作")
    void shouldAggregateMixedIssues() {
        LocalDateTime base = LocalDateTime.now().minusMinutes(50);
        IotEvent dup = event("dup", base);
        dup.setCanonicalId(9L);
        List<IotEvent> events = List.of(
                dup,
                event("b", base.minusMinutes(1)),
                event("c", base.plusMinutes(30)));

        QualityReport report = service.assess("SN-001", events, rules());

        assertFalse(report.healthy());
        assertEquals(1, report.duplicateCount());
        assertEquals(1, report.outOfOrderCount());
        assertTrue(report.missingCount() >= 1);
        assertTrue(report.recommendedActions().containsAll(
                List.of(IotEventQualityService.ACTION_DEDUPE, IotEventQualityService.ACTION_REPULL)));
    }

    @Test
    @DisplayName("排序：sortedByTime 过滤 null 并按时间升序")
    void shouldSortByTime() {
        LocalDateTime base = LocalDateTime.now().minusMinutes(10);
        List<IotEvent> events = new ArrayList<>();
        events.add(null);
        events.add(event("b", base.plusMinutes(5)));
        events.add(event("a", base));

        List<IotEvent> sorted = service.sortedByTime(events);

        assertEquals(2, sorted.size());
        assertTrue(sorted.get(0).getCreateTime().isBefore(sorted.get(1).getCreateTime()));
    }

    @Test
    @DisplayName("发现项字段完整：detail 非空便于追溯")
    void shouldExposeDetailForTraceability() {
        LocalDateTime base = LocalDateTime.now().minusMinutes(10);
        List<IotEvent> events = List.of(event("a", base), event("b", base.minusMinutes(3)));

        List<Finding> findings = service.assess("SN-001", events, rules()).findings();

        assertFalse(findings.isEmpty());
        assertTrue(findings.get(0).detail().contains("SN-001"));
    }
}
