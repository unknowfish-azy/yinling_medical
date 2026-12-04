package com.example.ylysh.service;

import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 优先干预名单：既要给出可执行的排序，也要在证据不足时退化为"只按缺口排"而不是硬造预测。
 */
class UpliftServiceTest {

    private final ElderService elderService = mock(ElderService.class);
    private final MedicationPlanService planService = mock(MedicationPlanService.class);
    private final VoiceRecordService recordService = mock(VoiceRecordService.class);
    private final RiskScoringService riskService = mock(RiskScoringService.class);
    private final EffectAnalysisService effectService = mock(EffectAnalysisService.class);
    /** 按老人注入的数据，测试里直接给结果，不依赖 MyBatis-Plus 的 wrapper 匹配 */
    private final Map<Long, Elder> eldersById = new LinkedHashMap<>();
    private final Map<Long, List<MedicationPlan>> plansByElder = new LinkedHashMap<>();
    private final Map<Long, List<VoiceRecord>> recordsByElder = new LinkedHashMap<>();

    private final UpliftService service = new UpliftService(
            elderService, planService, recordService, riskService, effectService) {
        @Override
        protected Map<Long, Elder> eldersOf(Collection<Long> elderIds) {
            Map<Long, Elder> found = new LinkedHashMap<>();
            for (Long id : elderIds) {
                Elder elder = eldersById.get(id);
                if (elder != null) {
                    found.put(id, elder);
                }
            }
            return found;
        }

        @Override
        protected Map<Long, List<MedicationPlan>> plansOf(Collection<Long> elderIds) {
            return pick(plansByElder, elderIds);
        }

        @Override
        protected Map<Long, List<VoiceRecord>> recordsOf(Collection<Long> elderIds, LocalDateTime from) {
            return pick(recordsByElder, elderIds);
        }
    };

    private static <T> Map<Long, List<T>> pick(Map<Long, List<T>> source, Collection<Long> ids) {
        Map<Long, List<T>> found = new LinkedHashMap<>();
        for (Long id : ids) {
            if (source.containsKey(id)) {
                found.put(id, source.get(id));
            }
        }
        return found;
    }

    @Test
    @DisplayName("净效应可用时，预期提升取「自身缺口」与「群体净效应」的较小值")
    void expectedGainIsCappedByGapAndEffect() {
        givenEffect(23.8);
        // 老人 1：14 剂应服，确认 7 剂 → 50%，缺口 40
        givenElder(1L, "李建国", 7);
        // 老人 2：14 剂应服，确认 12 剂 → 85.7%，缺口约 4.3
        givenElder(2L, "王秀兰", 12);

        Map<String, Object> report = service.priorityList(List.of(1L, 2L), 14);

        assertEquals(true, report.get("available"));
        assertEquals("did_gap", report.get("method"));
        assertEquals(23.8, report.get("netEffect"));
        List<Map<String, Object>> items = items(report);
        assertEquals(2, items.size());

        Map<String, Object> first = items.get(0);
        assertEquals(1L, first.get("elderId"), "缺口大的老人应排在前面");
        assertEquals(50.0, first.get("adherence"));
        assertEquals(40.0, first.get("gap"));
        assertEquals(23.8, first.get("expectedGain"));
        assertTrue(String.valueOf(first.get("reason")).contains("23.8"));
        assertEquals(1, first.get("rank"));

        Map<String, Object> second = items.get(1);
        assertEquals(4.3, second.get("gap"));
        assertEquals(4.3, second.get("expectedGain"), "缺口小于净效应时，预期提升被自身缺口封顶");
    }

    @Test
    @DisplayName("外部传入同一份效应评估时不再重复查库，窗口口径也不会漂移")
    void reusesPrecomputedEffect() {
        // 管理端 /effect 已经算过全区 DiD。名单若自己再调一次 did()，
        // 不但多跑一遍查询，还会用默认的 7 天窗口，与面板上 14/30 天的结论对不上
        givenElder(1L, "李建国", 7);
        Map<String, Object> precomputed = Map.of("did", Map.of(
                "available", true, "enoughSamples", true, "absolute", 11.5));

        Map<String, Object> report = service.priorityList(List.of(1L), 14, precomputed);

        assertEquals("did_gap", report.get("method"));
        assertEquals(11.5, report.get("netEffect"));
        assertEquals(11.5, items(report).get(0).get("expectedGain"));
        verify(effectService, never()).did(any());
        verify(effectService, never()).did(any(), anyInt());
    }

    @Test
    @DisplayName("缺少对照时退化为缺口排序，不把缺口说成预期疗效")
    void degradesToGapOnlyWithoutControl() {
        givenEffect(null);
        givenElder(1L, "李建国", 7);

        Map<String, Object> report = service.priorityList(List.of(1L), 14);

        assertEquals("gap_only", report.get("method"));
        assertNull(report.get("netEffect"));
        Map<String, Object> first = items(report).get(0);
        assertNull(first.get("expectedGain"), "没有净效应就不能给出预期提升");
        assertEquals(40.0, first.get("gap"));
        assertTrue(String.valueOf(report.get("methodText")).contains("不是效果预测"));
        assertTrue(String.join(" ", strings(report.get("caveats")))
                .contains("不代表干预一定有效"));
    }

    @Test
    @DisplayName("窗口内只有应服、没有任何结果的老人先排除，提示补确认")
    void skipsEldersWithoutAnyResult() {
        givenEffect(23.8);
        givenElder(1L, "李建国", 0);

        Map<String, Object> report = service.priorityList(List.of(1L), 14);

        assertFalse(Boolean.TRUE.equals(report.get("available")));
        assertTrue(items(report).isEmpty());
        List<Map<String, Object>> skipped = skipped(report);
        assertEquals(1, skipped.size());
        assertTrue(String.valueOf(skipped.get(0).get("reason")).contains("补确认"));
        assertTrue(String.valueOf(report.get("note")).contains("没有需要优先干预"));
    }

    @Test
    @DisplayName("已达到达标线的老人不占用名单名额")
    void excludesEldersAtTarget() {
        givenEffect(23.8);
        givenElder(1L, "李建国", 14);

        Map<String, Object> report = service.priorityList(List.of(1L), 14);

        assertEquals(0, report.get("candidateCount"));
        assertTrue(items(report).isEmpty());
    }

    // ------------------------------------------------------------------

    private void givenEffect(Double absolute) {
        Map<String, Object> did = absolute == null
                ? Map.of("available", true, "did", Map.of("available", false,
                        "note", "样本不足"))
                : Map.of("available", true, "did", Map.of("available", true,
                        "enoughSamples", true, "absolute", absolute));
        when(effectService.did(any())).thenReturn(did);
    }

    /** 一位老人：1 条启用计划（每天 1 剂，14 天共 14 剂）+ confirmed 条已确认记录 */
    private void givenElder(long elderId, String name, int confirmed) {
        Elder elder = new Elder();
        elder.setId(elderId);
        elder.setName(name);
        elder.setAge(78);
        eldersById.put(elderId, elder);

        MedicationPlan plan = new MedicationPlan();
        plan.setId(elderId * 10);
        plan.setElderId(elderId);
        plan.setMedicineName("苯磺酸氨氯地平片");
        plan.setDosage("1片");
        plan.setRemindTime(LocalTime.of(0, 1));
        plan.setStatus(1);
        plan.setCreatedAt(LocalDateTime.now().minusDays(60));
        plansByElder.put(elderId, List.of(plan));

        List<VoiceRecord> records = new ArrayList<>();
        for (int i = 0; i < confirmed; i++) {
            VoiceRecord record = new VoiceRecord();
            record.setId((long) (i + 1));
            record.setElderId(elderId);
            record.setPlanId(plan.getId());
            record.setStatus(3);
            // 固定用当天 9 点，别用 now().minusHours(2)：凌晨跑测试会滑出 14 天窗口
            record.setCreatedAt(LocalDateTime.of(LocalDate.now().minusDays(i % 13), LocalTime.of(9, 0)));
            records.add(record);
        }
        recordsByElder.put(elderId, records);
        when(riskService.analyze(anyLong(), anyString(), any(), any()))
                .thenReturn(Map.of("score", 62, "level", "中风险", "factors", List.of()));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> items(Map<String, Object> report) {
        return (List<Map<String, Object>>) report.get("items");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> skipped(Map<String, Object> report) {
        Object value = report.get("skipped");
        assertNotNull(value);
        return (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private List<String> strings(Object value) {
        return (List<String>) value;
    }
}
