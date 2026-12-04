package com.example.ylysh.ml;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模型文件的向后兼容：特征集从 11 维扩到 15 维后，旧模型不能突然失效。
 * <p>
 * 规则是"按特征键对齐、缺失维度按均值处理"。这样旧模型仍能给出概率，
 * 但模型卡必须如实说明缺了哪几维——不能一边用 11 维模型一边对外宣称用了多模态。
 */
class RiskModelBackwardCompatTest {

    private static final RiskFeatures FEATURES = new RiskFeatures(
            0.4, 0.3, 0.5, 0.6, 0.2, 0.1, 0.35, 0.3, 1, 0, 0,
            0.8, 0.5, 0.4, 0.5);

    @Test
    @DisplayName("旧模型（11 维、无新增特征）仍可预测，且不因缺维返回 NaN")
    void shouldStillPredictWithLegacyElevenDimModel() {
        RiskModel legacy = legacyModel();
        double raw = legacy.rawScore(FEATURES);
        assertFalse(Double.isNaN(raw), "旧模型不应因新增维度返回 NaN");
        double probability = legacy.predict(FEATURES);
        assertTrue(probability > 0 && probability < 1, "概率应落在 (0,1)，实际 " + probability);
    }

    @Test
    @DisplayName("旧模型的覆盖度报告必须列出缺失的四个模态维度")
    void shouldReportMissingDimensions() {
        Map<String, Object> coverage = legacyModel().featureCoverage();

        assertEquals(15, coverage.get("total"));
        assertEquals(11, coverage.get("covered"));
        assertEquals(false, coverage.get("complete"));
        @SuppressWarnings("unchecked")
        List<String> missing = (List<String>) coverage.get("missing");
        assertEquals(List.of("heartAlert7", "fall7", "nightBox7", "photoMismatch14"), missing);
    }

    @Test
    @DisplayName("新模型按特征键对齐：键顺序变了结果也不变")
    void shouldAlignByFeatureKeyNotPosition() {
        RiskModel ordered = fullModel(RiskFeatures.KEYS);
        List<String> reversed = new ArrayList<>(RiskFeatures.KEYS);
        java.util.Collections.reverse(reversed);
        RiskModel shuffled = reorganize(ordered, reversed);

        assertEquals(ordered.rawScore(FEATURES), shuffled.rawScore(FEATURES), 1e-9,
                "键顺序变化不应改变打分");
    }

    @Test
    @DisplayName("设备/图像维度确实进入打分：抬高心率异常会推高 logit")
    void shouldUseDeviceDimensionInScore() {
        RiskModel model = fullModel(RiskFeatures.KEYS);
        double base = model.rawScore(FEATURES);
        RiskFeatures withHeart = new RiskFeatures(
                0.4, 0.3, 0.5, 0.6, 0.2, 0.1, 0.35, 0.3, 1, 0, 0,
                1.0, 0.5, 0.4, 0.5);
        assertTrue(model.rawScore(withHeart) > base, "心率异常权重为正时，该维升高应推高风险");
    }

    @Test
    @DisplayName("解释明细带模态标签，便于前端分「行为/设备/图像」展示")
    void shouldTagModalityInExplanation() {
        List<Map<String, Object>> items = fullModel(RiskFeatures.KEYS).explain(FEATURES);
        assertEquals(15, items.size());
        assertTrue(items.stream().anyMatch(item -> "device".equals(item.get("modality"))));
        assertTrue(items.stream().anyMatch(item -> "image".equals(item.get("modality"))));
    }

    /** 11 维旧模型：featureKeys 只有前 11 个 */
    private RiskModel legacyModel() {
        RiskModel model = new RiskModel();
        model.setVersion("risk-lr-legacy");
        List<String> keys = new ArrayList<>(RiskFeatures.KEYS.subList(0, 11));
        model.setFeatureKeys(keys);
        model.setFeatureNames(new ArrayList<>(RiskFeatures.NAMES.subList(0, 11)));
        model.setWeights(weights(11, 0.4));
        model.setMeans(new double[11]);
        model.setStds(new double[11]);
        java.util.Arrays.fill(model.getStds(), 1.0);
        model.setBias(-1.2);
        return model;
    }

    /** 15 维完整模型：设备维权重故意给正数，便于验证"维度确实生效" */
    private RiskModel fullModel(List<String> keys) {
        RiskModel model = new RiskModel();
        model.setVersion("risk-lr-v2");
        model.setFeatureKeys(new ArrayList<>(keys));
        model.setFeatureNames(new ArrayList<>(RiskFeatures.NAMES));
        model.setWeights(weights(15, 0.4));
        model.setMeans(new double[15]);
        model.setStds(new double[15]);
        java.util.Arrays.fill(model.getStds(), 1.0);
        model.setBias(-1.2);
        return model;
    }

    private double[] weights(int size, double base) {
        double[] weights = new double[size];
        for (int i = 0; i < size; i++) {
            weights[i] = base + i * 0.05;
        }
        return weights;
    }

    /** 按新顺序重排 keys/weights/means/stds，模拟"同一模型存成不同键序" */
    private RiskModel reorganize(RiskModel source, List<String> newOrder) {
        RiskModel model = new RiskModel();
        model.setVersion(source.getVersion());
        model.setBias(source.getBias());
        List<String> keys = new ArrayList<>();
        List<String> names = new ArrayList<>();
        double[] weights = new double[newOrder.size()];
        double[] means = new double[newOrder.size()];
        double[] stds = new double[newOrder.size()];
        for (int i = 0; i < newOrder.size(); i++) {
            String key = newOrder.get(i);
            int old = source.getFeatureKeys().indexOf(key);
            keys.add(key);
            names.add(RiskFeatures.nameOf(key));
            weights[i] = source.getWeights()[old];
            means[i] = source.getMeans()[old];
            stds[i] = source.getStds()[old];
        }
        model.setFeatureKeys(keys);
        model.setFeatureNames(names);
        model.setWeights(weights);
        model.setMeans(means);
        model.setStds(stds);
        return model;
    }
}
