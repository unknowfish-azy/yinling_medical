package com.example.ylysh.service;

import com.example.ylysh.ml.RiskFeatures;
import com.example.ylysh.ml.RiskModel;
import com.example.ylysh.ml.RiskSample;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旧模型（11 维）进入 15 维漂移监控时的兼容性回归。
 * <p>
 * 背景：特征集从 11 维扩到 15 维后，模型卡接口直接 500 ——
 * 漂移监控按 {@code RiskFeatures.size()} 遍历，而旧模型只有 11 维的 means/stds，
 * 数组越界；修好越界后又在汇总处二次崩：新增维度的 SMD 为 null，
 * {@code ((Number) item.get("smd")).doubleValue()} 直接 NPE。
 * 这两个坑都是"用旧模型、跑新代码"才会踩到，单测必须锁住。
 */
class ModelDriftLegacyDimensionTest {

    /** 构造一个只训练过 11 维的旧模型 */
    private RiskModel legacyModel() {
        int dims = 11;
        RiskModel model = new RiskModel();
        model.setVersion("risk-lr-20261101-legacy");
        double[] means = new double[dims];
        double[] stds = new double[dims];
        double[] weights = new double[dims];
        for (int i = 0; i < dims; i++) {
            means[i] = 0.2;
            stds[i] = 0.1;
            weights[i] = 0.15 * (i + 1);
        }
        model.setMeans(means);
        model.setStds(stds);
        model.setWeights(weights);
        model.setFeatureKeys(new ArrayList<>(RiskFeatures.KEYS.subList(0, dims)));
        return model;
    }

    /** 6 条样本：够 MIN_SMD_SAMPLES，不够 PSI 的 20 条 */
    private List<RiskSample> samples(int count, double missed7, double heartAlert7) {
        List<RiskSample> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            RiskFeatures features = new RiskFeatures(missed7, 0.2, 0.1, 0.0, 0.0,
                    0.1, 0.2, 0.2, 0.0, 0.0, 0.0, heartAlert7, 0, 0, 0);
            list.add(new RiskSample(1L, LocalDateTime.now().minusDays(i), features, 0));
        }
        return list;
    }

    @Test
    @DisplayName("旧 11 维模型不会让漂移监控越界，未训练维度标为未参与训练")
    void legacyModelDoesNotOverflow() {
        ModelDriftService service = new ModelDriftService(null, null, null);
        List<Map<String, Object>> features = service.buildFeatures(samples(6, 0.2, 0), legacyModel(), false);

        assertEquals(RiskFeatures.size(), features.size(), "应逐维输出全部特征，未训练的也要列出");
        for (int i = 0; i < 11; i++) {
            assertNotNull(features.get(i).get("smd"), "已训练维度必须有 SMD：" + features.get(i).get("key"));
        }
        for (int i = 11; i < RiskFeatures.size(); i++) {
            Map<String, Object> item = features.get(i);
            assertNull(item.get("smd"), "未训练维度不应给出 SMD：" + item.get("key"));
            assertNull(item.get("psi"));
            assertEquals("未参与训练", item.get("status"));
            assertNotNull(item.get("note"));
        }
    }

    @Test
    @DisplayName("汇总遇到未训练维度不抛空指针，并如实报告监控了几维")
    void summarizeHandlesNullSmd() {
        ModelDriftService service = new ModelDriftService(null, null, null);
        Map<String, Object> summary = service.summarize(samples(6, 0.2, 0), legacyModel(), false);

        assertEquals(true, summary.get("available"));
        assertEquals(11, summary.get("monitoredDims"));
        assertEquals(RiskFeatures.size(), summary.get("totalDims"));
        assertNotNull(summary.get("maxSmd"), "最大 SMD 不该是 null");
        assertNotNull(summary.get("maxFeature"));
        assertFalse("—".equals(summary.get("maxFeature")), "应能指出具体特征名");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> features = (List<Map<String, Object>>) summary.get("features");
        assertEquals(RiskFeatures.size(), features.size());
        // 排序后无 SMD 的条目应沉到最后，且不参与 maxSmd 比较
        for (int i = 0; i < 11; i++) {
            assertNotNull(features.get(i).get("smd"), "有 SMD 的条目应排在前面");
        }
        for (int i = 11; i < features.size(); i++) {
            assertNull(features.get(i).get("smd"), "无 SMD 的条目应排在后面");
        }
    }

    @Test
    @DisplayName("15 维新模型仍能正常算漂移，监控维度等于特征集维度")
    void currentModelCoversAllDims() {
        RiskModel model = legacyModel();
        int dims = RiskFeatures.size();
        double[] means = new double[dims];
        double[] stds = new double[dims];
        double[] weights = new double[dims];
        for (int i = 0; i < dims; i++) {
            means[i] = 0.2;
            stds[i] = 0.1;
            weights[i] = 0.1;
        }
        model.setMeans(means);
        model.setStds(stds);
        model.setWeights(weights);
        model.setFeatureKeys(new ArrayList<>(RiskFeatures.KEYS));

        ModelDriftService service = new ModelDriftService(null, null, null);
        Map<String, Object> summary = service.summarize(samples(6, 0.2, 0), model, false);

        assertEquals(dims, summary.get("monitoredDims"));
        assertTrue(((Number) summary.get("maxSmd")).doubleValue() >= 0);
    }
}
