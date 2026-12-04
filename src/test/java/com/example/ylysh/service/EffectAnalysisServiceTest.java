package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.AgentAlert;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.mapper.AgentAlertMapper;
import com.example.ylysh.mapper.MedicationPlanMapper;
import com.example.ylysh.mapper.VoiceRecordMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 双重差分效应评估单元测试：验证净效应计算、对照组作用与样本不足时的诚实提示。
 */
class EffectAnalysisServiceTest {

    private final AgentAlertMapper alertMapper = mock(AgentAlertMapper.class);
    private final VoiceRecordMapper voiceRecordMapper = mock(VoiceRecordMapper.class);
    private final MedicationPlanMapper planMapper = mock(MedicationPlanMapper.class);
    private final EffectAnalysisService service =
            new EffectAnalysisService(alertMapper, voiceRecordMapper, planMapper);

    /** 预警锚点日：10 天前，保证 7 天随访窗口已经走完 */
    private final LocalDate anchor = LocalDate.now().minusDays(10);

    @Test
    @DisplayName("仅干预组提升时，净效应应等于干预组前后差")
    void shouldSubtractControlTrend() {
        List<AgentAlert> alerts = new ArrayList<>();
        List<VoiceRecord> records = new ArrayList<>();
        List<MedicationPlan> plans = new ArrayList<>();

        // 干预组 3 位：42.9% → 100%，前后差约 +57.1
        for (long id = 1; id <= 3; id++) {
            alerts.add(alert(id, 1));
            plans.add(plan(id));
            records.addAll(recordsOf(id, 3, 7));
        }
        // 对照组 3 位：57.1% → 57.1%，前后差 0（代表时间趋势）
        for (long id = 4; id <= 6; id++) {
            alerts.add(alert(id, 2));
            plans.add(plan(id));
            records.addAll(recordsOf(id, 4, 4));
        }
        stub(alerts, records, plans);

        Map<String, Object> result = service.did(List.of(1L, 2L, 3L, 4L, 5L, 6L), 7);

        assertEquals(true, result.get("available"));
        Map<?, ?> did = (Map<?, ?>) result.get("did");
        assertEquals(true, did.get("available"));
        assertEquals(true, did.get("enoughSamples"));
        double absolute = (Double) did.get("absolute");
        assertTrue(absolute > 50 && absolute < 60, "净效应应约为 57，实际为 " + absolute);
        // 组内方差为 0，置信区间退化为一个点，仍应判定显著
        assertEquals(true, did.get("significant"));
        assertTrue(String.valueOf(did.get("interpretation")).contains("净提升"));
    }

    @Test
    @DisplayName("效果评估同时给出倾向得分匹配作为第二口径")
    void shouldExposePsmAsSecondEstimate() {
        List<AgentAlert> alerts = new ArrayList<>();
        List<VoiceRecord> records = new ArrayList<>();
        List<MedicationPlan> plans = new ArrayList<>();
        for (long id = 1; id <= 3; id++) {
            alerts.add(alert(id, 1));
            plans.add(plan(id));
            records.addAll(recordsOf(id, 3, 7));
        }
        for (long id = 4; id <= 6; id++) {
            alerts.add(alert(id, 2));
            plans.add(plan(id));
            records.addAll(recordsOf(id, 4, 4));
        }
        stub(alerts, records, plans);

        Map<String, Object> result = service.did(List.of(1L, 2L, 3L, 4L, 5L, 6L), 7);

        Map<?, ?> psm = (Map<?, ?>) result.get("psm");
        assertNotNull(psm, "效果评估必须同时输出 PSM，不能只给 DiD");
        assertTrue(String.valueOf(psm.get("method")).contains("倾向得分匹配"));
        assertEquals(4, ((List<?>) psm.get("covariates")).size(), "PSM 应声明四个协变量");
        assertNotNull(psm.get("balanceBefore"));
        assertNotNull(psm.get("balanceAfter"));
        // 两组基线（干预前依从率）明显不同，匹配后方向应与 DiD 一致：干预组更好
        if (Boolean.TRUE.equals(psm.get("available"))) {
            double att = ((Number) psm.get("att")).doubleValue();
            assertTrue(att > 0, "干预组前后提升更多，ATT 应为正，实际 " + att);
            assertTrue(psm.containsKey("relationToDid"), "必须说明与 DiD 的关系，避免被当成同一结论");
        }
    }

    @Test
    @DisplayName("两组同步改善时应判定为「不是系统的作用」")
    void shouldNotCreditSystemWhenBothArmsImprove() {
        List<AgentAlert> alerts = new ArrayList<>();
        List<VoiceRecord> records = new ArrayList<>();
        List<MedicationPlan> plans = new ArrayList<>();
        for (long id = 1; id <= 6; id++) {
            alerts.add(alert(id, id <= 3 ? 1 : 2));
            plans.add(plan(id));
            // 两组都是 42.9% → 100%，时间趋势完全相同
            records.addAll(recordsOf(id, 3, 7));
        }
        stub(alerts, records, plans);

        Map<String, Object> result = service.did(List.of(1L, 2L, 3L, 4L, 5L, 6L), 7);

        Map<?, ?> did = (Map<?, ?>) result.get("did");
        assertEquals(0.0, (Double) did.get("absolute"), 0.01);
        assertEquals(false, did.get("significant"));
        assertTrue(String.valueOf(did.get("interpretation")).contains("跨过 0"));
    }

    @Test
    @DisplayName("每组老人不足 3 位时明确提示样本不足，不把差异包装成结论")
    void shouldRefuseConclusionWithFewSamples() {
        List<AgentAlert> alerts = new ArrayList<>();
        List<VoiceRecord> records = new ArrayList<>();
        List<MedicationPlan> plans = new ArrayList<>();
        for (long id = 1; id <= 2; id++) {
            alerts.add(alert(id, 1));
            plans.add(plan(id));
            records.addAll(recordsOf(id, 3, 7));
        }
        for (long id = 3; id <= 4; id++) {
            alerts.add(alert(id, 2));
            plans.add(plan(id));
            records.addAll(recordsOf(id, 4, 4));
        }
        stub(alerts, records, plans);

        Map<String, Object> result = service.did(List.of(1L, 2L, 3L, 4L), 7);

        Map<?, ?> did = (Map<?, ?>) result.get("did");
        assertEquals(false, did.get("enoughSamples"));
        assertEquals(false, did.get("significant"));
        assertTrue(String.valueOf(did.get("interpretation")).contains("样本不足"));
        assertTrue(((List<?>) result.get("caveats")).stream()
                .anyMatch(item -> String.valueOf(item).contains("选择偏倚")));
    }

    @Test
    @DisplayName("没有已处置预警时不编造效应")
    void shouldBeUnavailableWithoutAlerts() {
        stub(List.of(), List.of(), List.of());

        Map<String, Object> result = service.did(List.of(1L), 7);

        assertEquals(false, result.get("available"));
        assertNotNull(result.get("note"));
        assertTrue(String.valueOf(result.get("note")).contains("主动巡检预警"));
    }

    @Test
    @DisplayName("未绑定老人时直接返回不可用，不抛异常")
    void shouldBeUnavailableWithoutElders() {
        Map<String, Object> result = service.did(List.of());

        assertEquals(false, result.get("available"));
        assertFalse(result.containsKey("did") && ((Map<?, ?>) result.get("did")).get("available") == Boolean.TRUE);
        // 不可用时也要给出 psm 的结构，前端才能稳定显示"为什么不足"
        assertNotNull(result.get("psm"), "不可用响应也应包含 psm 字段");
        assertEquals(false, ((Map<?, ?>) result.get("psm")).get("available"));
    }

    @Test
    @DisplayName("分组分层只切分同一批样本：单组覆盖全体时净效应与总结论完全一致")
    void groupsReuseTheSameSamplesAsGlobal() {
        List<AgentAlert> alerts = new ArrayList<>();
        List<VoiceRecord> records = new ArrayList<>();
        List<MedicationPlan> plans = new ArrayList<>();
        for (long id = 1; id <= 3; id++) {
            alerts.add(alert(id, 1));
            plans.add(plan(id));
            records.addAll(recordsOf(id, 3, 7));
        }
        for (long id = 4; id <= 6; id++) {
            alerts.add(alert(id, 2));
            plans.add(plan(id));
            records.addAll(recordsOf(id, 4, 4));
        }
        stub(alerts, records, plans);

        Map<Long, String> oneCommunity = new java.util.LinkedHashMap<>();
        for (long id = 1; id <= 6; id++) {
            oneCommunity.put(id, "朝阳社区");
        }
        Map<String, Object> result = service.didWithGroups(
                List.of(1L, 2L, 3L, 4L, 5L, 6L), 7, oneCommunity);

        Map<?, ?> global = (Map<?, ?>) result.get("global");
        Map<?, ?> groups = (Map<?, ?>) result.get("groups");
        assertEquals(1, groups.size(), "只传一个分组时只应有一组");
        Map<?, ?> group = (Map<?, ?>) groups.get("朝阳社区");
        assertEquals(3, group.get("interventionSamples"));
        assertEquals(3, group.get("controlSamples"));
        assertEquals(((Map<?, ?>) global.get("did")).get("absolute"), group.get("didAbsolute"),
                "分组切的是同一批样本，单组覆盖全体时净效应必须与全区一致");
    }

    @Test
    @DisplayName("分组内只有一组样本时明确说无法估算，不用全区结论顶替")
    void groupWithSingleArmRefusesEstimate() {
        List<AgentAlert> alerts = new ArrayList<>();
        List<VoiceRecord> records = new ArrayList<>();
        List<MedicationPlan> plans = new ArrayList<>();
        for (long id = 1; id <= 3; id++) {
            alerts.add(alert(id, 1));
            plans.add(plan(id));
            records.addAll(recordsOf(id, 3, 7));
        }
        for (long id = 4; id <= 6; id++) {
            alerts.add(alert(id, 2));
            plans.add(plan(id));
            records.addAll(recordsOf(id, 4, 4));
        }
        stub(alerts, records, plans);

        // 干预组在朝阳、对照组在幸福：两个社区各自只有一组样本
        Map<Long, String> split = new java.util.LinkedHashMap<>();
        for (long id = 1; id <= 3; id++) {
            split.put(id, "朝阳社区");
        }
        for (long id = 4; id <= 6; id++) {
            split.put(id, "幸福社区");
        }
        Map<String, Object> result = service.didWithGroups(
                List.of(1L, 2L, 3L, 4L, 5L, 6L), 7, split);

        Map<?, ?> groups = (Map<?, ?>) result.get("groups");
        assertEquals(2, groups.size());
        Map<?, ?> chaoyang = (Map<?, ?>) groups.get("朝阳社区");
        Map<?, ?> xingfu = (Map<?, ?>) groups.get("幸福社区");
        assertEquals(false, chaoyang.get("didAvailable"), "只有干预组样本时不能给净效应");
        assertEquals(false, xingfu.get("didAvailable"));
        assertNotNull(chaoyang.get("note"), "不可用时必须说明原因，不能留空让前端猜");
        // 全区仍然是可估的：分组缺样本不代表全区缺样本
        assertNotNull(((Map<?, ?>) result.get("global")).get("did"));
    }

    @SuppressWarnings("unchecked")
    private void stub(List<AgentAlert> alerts, List<VoiceRecord> records, List<MedicationPlan> plans) {
        when(alertMapper.selectList(any(Wrapper.class))).thenReturn(alerts);
        when(voiceRecordMapper.selectList(any(Wrapper.class))).thenReturn(records);
        when(planMapper.selectList(any(Wrapper.class))).thenReturn(plans);
    }

    private AgentAlert alert(long elderId, int status) {
        AgentAlert alert = new AgentAlert();
        alert.setElderId(elderId);
        alert.setElderName("老人" + elderId);
        alert.setStatus(status);
        alert.setRiskScore(70);
        alert.setCreatedAt(anchor.atTime(10, 0));
        return alert;
    }

    private MedicationPlan plan(long elderId) {
        MedicationPlan plan = new MedicationPlan();
        plan.setId(elderId * 100);
        plan.setElderId(elderId);
        plan.setMedicineName("氨氯地平");
        plan.setRemindTime(LocalTime.of(8, 0));
        plan.setStatus(1);
        plan.setDeleted(0);
        plan.setCreatedAt(anchor.minusDays(60).atTime(9, 0));
        return plan;
    }

    /** 前窗口放 preHit 条已确认记录，后窗口放 postHit 条，每天一条 */
    private List<VoiceRecord> recordsOf(long elderId, int preHit, int postHit) {
        List<VoiceRecord> records = new ArrayList<>();
        records.addAll(confirmed(elderId, anchor.minusDays(7), preHit));
        records.addAll(confirmed(elderId, anchor, postHit));
        return records;
    }

    private List<VoiceRecord> confirmed(long elderId, LocalDate start, int count) {
        List<VoiceRecord> records = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            VoiceRecord record = new VoiceRecord();
            record.setId(elderId * 1000 + start.hashCode() % 100 * 10L + i);
            record.setElderId(elderId);
            record.setStatus(VoiceRecord.STATUS_CONFIRMED);
            record.setCreatedAt(LocalDateTime.of(start.plusDays(i), LocalTime.of(9, 0)));
            records.add(record);
        }
        return records;
    }
}
