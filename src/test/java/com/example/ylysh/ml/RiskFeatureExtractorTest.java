package com.example.ylysh.ml;

import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.VoiceRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 特征提取的窗口与模态口径测试。
 * <p>
 * 重点不是"算得准不准"，而是三条容易出事的边界：
 * 未来事件不能进来、没有数据时不能当低风险、四个新维度必须真的来自对应模态。
 */
class RiskFeatureExtractorTest {

    private final RiskFeatureExtractor extractor = new RiskFeatureExtractor();

    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 14, 20, 0);

    @Test
    @DisplayName("设备事件只统计目标时间点之前 7 天内、且与 at 同一窗口")
    void shouldOnlyCountIotInsideWindowBeforeTarget() {
        List<IotEvent> events = new ArrayList<>();
        events.add(iot("heart_rate", "warning", AT.minusDays(1)));
        events.add(iot("heart_rate", "normal", AT.minusDays(1)));   // 正常值不算异常
        events.add(iot("heart_rate", "danger", AT.minusDays(8)));   // 超出 7 天窗口
        events.add(iot("heart_rate", "danger", AT.plusHours(2)));   // 未来事件，必须排除

        RiskFeatures features = extractor.features(List.of(), AT, null, events);
        // 只有 1 次有效 → min(1,5)/5 = 0.2
        assertEquals(0.2, features.heartAlert7(), 1e-9);
    }

    @Test
    @DisplayName("夜间开盒只算 22:00-06:00，白天开盒不计入")
    void shouldOnlyCountNightBoxOpen() {
        List<IotEvent> events = List.of(
                iot("box_open", "normal", AT.minusDays(1).withHour(23)),
                iot("box_open", "normal", AT.minusDays(2).withHour(3)),
                iot("box_open", "normal", AT.minusDays(3).withHour(14)));

        RiskFeatures features = extractor.features(List.of(), AT, null, events);
        // 2 次夜间 → min(2,5)/5 = 0.4
        assertEquals(0.4, features.nightBox7(), 1e-9);
    }

    @Test
    @DisplayName("跌倒次数按 2 次封顶，避免单次事件被无限放大")
    void shouldCapFalls() {
        List<IotEvent> events = List.of(
                iot("fall", "danger", AT.minusDays(1)),
                iot("fall", "danger", AT.minusDays(2)),
                iot("fall", "danger", AT.minusDays(3)));

        RiskFeatures features = extractor.features(List.of(), AT, null, events);
        assertEquals(1.0, features.fall7(), 1e-9);
    }

    @Test
    @DisplayName("照片核验不一致率只按已核验的记录算分母")
    void shouldUseVerifiedPhotosAsDenominator() {
        List<VoiceRecord> prior = List.of(
                record(AT.minusDays(1), 3, "mismatch"),
                record(AT.minusDays(2), 3, "matched"),
                record(AT.minusDays(3), 3, null),          // 没拍照，既不算一致也不算不一致
                record(AT.minusDays(4), 6, "matched"),
                record(AT.minusDays(20), 3, "mismatch")); // 超出 14 天窗口

        RiskFeatures features = extractor.features(prior, AT, null, List.of());
        // 窗口内已核验 3 条（mismatch/matched/matched），不一致 1 条
        assertEquals(1.0 / 3, features.photoMismatch14(), 1e-9);
    }

    @Test
    @DisplayName("没有任何设备与照片数据时，新增四维取 0 而不是先验值")
    void shouldUseZeroWhenModalityMissing() {
        RiskFeatures features = extractor.features(List.of(), AT, null, List.of());

        assertEquals(0, features.heartAlert7(), 1e-9);
        assertEquals(0, features.fall7(), 1e-9);
        assertEquals(0, features.nightBox7(), 1e-9);
        assertEquals(0, features.photoMismatch14(), 1e-9);
        // 而漏服率类特征缺失时仍按先验 0.15，两者语义不同
        assertEquals(0.15, features.missed7(), 1e-9);
    }

    @Test
    @DisplayName("训练样本同样只回看样本时间点之前的设备事件")
    void shouldNotLeakFutureIotIntoTrainingSamples() {
        List<VoiceRecord> records = List.of(
                record(AT.minusDays(2), 3, null),
                record(AT.minusHours(1), 6, null));
        // 两条事件都落在两条样本之间，用来验证"只回看样本时间点之前"
        List<IotEvent> events = List.of(
                iot("heart_rate", "danger", AT.minusDays(3)),
                iot("heart_rate", "danger", AT.minusHours(2)));

        List<RiskSample> samples = extractor.extract(records, events);
        assertEquals(2, samples.size());
        // 第一条样本不应看到 AT-30min 的事件
        assertEquals(1.0 / 5, samples.get(0).features().heartAlert7(), 1e-9);
        // 第二条样本能看到，共 2 次
        assertEquals(2.0 / 5, samples.get(1).features().heartAlert7(), 1e-9);
    }

    @Test
    @DisplayName("特征集为 15 维，且每个键都有中文名与模态")
    void shouldExposeConsistentFeatureMetadata() {
        assertEquals(15, RiskFeatures.size());
        assertEquals(RiskFeatures.size(), RiskFeatures.KEYS.size());
        assertEquals(RiskFeatures.size(), RiskFeatures.NAMES.size());
        assertEquals(RiskFeatures.size(), RiskFeatures.MODALITIES.size());
        assertTrue(RiskFeatures.MODALITIES.contains("device"));
        assertTrue(RiskFeatures.MODALITIES.contains("image"));
        assertEquals(15, new RiskFeatures(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0).toVector().length);
    }

    private IotEvent iot(String type, String level, LocalDateTime time) {
        IotEvent event = new IotEvent();
        event.setEventType(type);
        event.setLevel(level);
        event.setCreateTime(time);
        return event;
    }

    private VoiceRecord record(LocalDateTime time, int status, String verifyStatus) {
        VoiceRecord record = new VoiceRecord();
        record.setCreatedAt(time);
        record.setStatus(status);
        record.setPhotoVerifyStatus(verifyStatus);
        return record;
    }
}
