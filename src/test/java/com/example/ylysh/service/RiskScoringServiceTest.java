package com.example.ylysh.service;

import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.ml.RiskFeatureExtractor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 风险评分模型单元测试：验证五维评分的边界与可解释输出。
 */
class RiskScoringServiceTest {

    private final RiskFeatureExtractor featureExtractor = new RiskFeatureExtractor();
    private final RiskModelService riskModelService = Mockito.mock(RiskModelService.class);
    private final RiskScoringService service = new RiskScoringService(featureExtractor, riskModelService);

    @Test
    @DisplayName("无任何用药记录时应为低风险，且五个维度均有输出")
    void noRecordsShouldBeLowRisk() {
        Map<String, Object> result = service.analyze(1L, "测试老人", List.of());

        assertEquals(0, ((Number) result.get("score")).intValue());
        assertEquals("低风险", result.get("level"));
        assertEquals(5, ((List<?>) result.get("explain")).size());
        assertEquals(5, ((List<?>) result.get("radar")).size());
        assertEquals(0, ((Number) ((Map<?, ?>) result.get("stats")).get("total")).intValue());
        assertNotNull(result.get("formulaText"));
        assertTrue(String.valueOf(result.get("modelNote")).contains("AI 模型中心"));
    }

    @Test
    @DisplayName("全部按时确认时风险分为 0")
    void allConfirmedShouldBeZeroRisk() {
        List<VoiceRecord> records = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            records.add(record(3, LocalDateTime.now().minusDays(i % 6)));
        }

        Map<String, Object> result = service.analyze(1L, "测试老人", records);

        assertEquals(0, ((Number) result.get("score")).intValue());
        assertEquals("低风险", result.get("level"));
        assertEquals(100.0, ((Number) ((Map<?, ?>) result.get("stats")).get("adherence")).doubleValue(), 0.01);
    }

    @Test
    @DisplayName("严重漏服、不适表达与待确认提醒会推高风险分并给出因素与建议")
    void badRecordsShouldRaiseRisk() {
        List<VoiceRecord> records = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        records.add(record(3, now.minusDays(1)));
        records.add(record(3, now.minusDays(2)));
        records.add(record(7, now.minusDays(1)));
        records.add(record(7, now.minusDays(2)));
        records.add(record(6, now.minusDays(3)));
        records.add(record(5, now.minusDays(3)));
        records.add(record(5, now.minusDays(4)));
        records.add(record(0, now.minusDays(4)));

        Map<String, Object> result = service.analyze(2L, "测试老人", records);
        int score = ((Number) result.get("score")).intValue();

        assertTrue(score > 20, "风险分应高于 20，实际为 " + score);
        assertTrue(score <= 100);
        List<?> factors = (List<?>) result.get("factors");
        assertFalse(factors.isEmpty());
        assertTrue(factors.stream().anyMatch(item -> String.valueOf(item).contains("严重漏服")));
        List<?> suggestions = (List<?>) result.get("suggestions");
        assertFalse(suggestions.isEmpty());
        assertFalse(String.valueOf(result.get("formulaText")).isBlank());

        Map<?, ?> explainItem = (Map<?, ?>) ((List<?>) result.get("explain")).get(0);
        assertNotNull(explainItem.get("weight"));
        assertNotNull(explainItem.get("evidence"));
        assertNotNull(explainItem.get("contribution"));
    }

    @Test
    @DisplayName("窗口外的记录不进风险分子：传 30 天数据也按 14 天口径统计")
    void recordsOutsideRiskWindowAreIgnored() {
        List<VoiceRecord> records = new ArrayList<>();
        records.add(record(3, LocalDateTime.now().minusDays(1)));
        records.add(record(3, LocalDateTime.now().minusDays(2)));
        // 14 天以外的 20 条已确认：如果被算进分子，同一份报告会与看板对不上
        for (int i = 0; i < 20; i++) {
            records.add(record(3, LocalDateTime.now().minusDays(20 + i)));
        }

        Map<String, Object> result = service.analyze(1L, "测试老人", records);
        Map<?, ?> stats = (Map<?, ?>) result.get("stats");

        assertEquals(2, ((Number) stats.get("total")).intValue());
        assertEquals(2, ((Number) stats.get("confirmed")).intValue());
        assertEquals(2, ((Number) stats.get("known")).intValue());
    }

    private VoiceRecord record(int status, LocalDateTime createdAt) {
        VoiceRecord record = new VoiceRecord();
        record.setStatus(status);
        record.setCreatedAt(createdAt);
        return record;
    }
}
