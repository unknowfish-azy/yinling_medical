package com.example.ylysh.ml;

import lombok.Data;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 已训练的风险模型产物（可直接序列化为 JSON 模型文件）。
 * <p>
 * 推理公式：z = bias + Σ weight[i] × (x[i] − mean[i]) / std[i]，p = sigmoid(a × z + b)，
 * 其中 a/b 为 Platt 校准参数；未校准时 a=1、b=0。
 */
@Data
public class RiskModel {

    /** 模型版本号，如 risk-lr-20261110-1732 */
    private String version;

    /** 算法说明 */
    private String algorithm;

    /** 训练时间（字符串，避免序列化对 Jackson 模块的额外依赖） */
    private String trainedAt;

    /** 训练数据来源说明 */
    private String dataSource;

    private List<String> featureKeys = new ArrayList<>();
    private List<String> featureNames = new ArrayList<>();
    private double[] means;
    private double[] stds;
    private double[] weights;
    private double bias;

    /**
     * 训练集分位数分桶边界：每个特征 5 个边界（10/30/50/70/90 分位），
     * 用于漂移监控的 PSI 计算。为空时回退为正态近似分桶。
     */
    private double[][] psiEdges;

    /** 判定阈值（在校准集上按 F1 最优选出，仅用于风险打标） */
    private double threshold;

    /** Platt 校准参数：p_calibrated = sigmoid(a × z + b)，为空时不做校准 */
    private Double calibrationA;

    private Double calibrationB;

    /** 校准前后对比（Brier、ECE 与校准曲线），用于证明概率可信度 */
    private Calibration calibration;

    /** 5 折分层交叉验证结果，用于报告指标稳定性 */
    private CrossValidation crossValidation;

    /** 多口径验证：分层随机留出、按老人分组留出、按时间外推 */
    private Map<String, Object> validation;

    /** 算法对比实验：GBDT 树桩与逻辑回归在同一交叉验证口径下的指标 */
    private Map<String, Object> benchmark;

    /**
     * 分群评估：按年龄段等维度拆分样本，输出各子群 AUC 与最差子群，
     * 避免整体指标掩盖某类老人的退化。
     */
    private Map<String, Object> groupEvaluation = new LinkedHashMap<>();

    /** 训练数据质量报告：样本量、正负比、时间跨度与重复样本等 */
    private Map<String, Object> dataQuality = new LinkedHashMap<>();

    /** 测试集 AUC 的 Bootstrap 95% 置信区间 */
    private Double aucCiLower;

    private Double aucCiUpper;

    private Dataset dataset;

    /** 阈值 0.5 下的评测指标 */
    private Metrics metrics;

    /** 最优阈值下的评测指标 */
    private Metrics bestMetrics;

    private double bestThreshold;

    /** ROC 曲线点（含 (0,0) 与 (1,1) 端点） */
    private List<RocPoint> roc = new ArrayList<>();

    /** 特征重要度（|标准化权重| 归一化） */
    private List<Importance> importance = new ArrayList<>();

    /** 训练损失曲线，用于证明模型确实收敛 */
    private List<LossPoint> lossCurve = new ArrayList<>();

    /** 训练过程中的提示，如样本偏少、类别不平衡 */
    private List<String> warnings = new ArrayList<>();

    private double positiveRate;

    /** 对单条特征向量做推理，返回 0~1 的漏服概率（已应用 Platt 校准） */
    public double predict(RiskFeatures features) {
        double z = rawScore(features);
        if (Double.isNaN(z)) {
            return -1;
        }
        double a = calibrationA == null ? 1.0 : calibrationA;
        double b = calibrationB == null ? 0.0 : calibrationB;
        return sigmoid(a * z + b);
    }

    /** 校准前的原始 logit，用于评估校准效果 */
    public double rawScore(RiskFeatures features) {
        if (weights == null || means == null || stds == null || features == null) {
            return Double.NaN;
        }
        double[] vector = features.toVector();
        double z = bias;
        if (featureKeys != null && !featureKeys.isEmpty()
                && featureKeys.size() == weights.length) {
            // 按特征键对齐：模型文件带 featureKeys 时以键为准，
            // 这样特征集从 11 维扩到 15 维后，旧模型只使用它当年见过的那些维度，
            // 新增维度按均值处理（z 贡献为 0），不需要立刻重训也能继续服务。
            for (int i = 0; i < weights.length; i++) {
                int index = RiskFeatures.KEYS.indexOf(featureKeys.get(i));
                if (index < 0 || index >= vector.length) {
                    continue;
                }
                double std = stds[i] == 0 ? 1 : stds[i];
                z += weights[i] * (vector[index] - means[i]) / std;
            }
            return z;
        }
        // 旧模型文件没有 featureKeys：按位置对齐，多出的新维度不参与
        for (int i = 0; i < weights.length && i < vector.length; i++) {
            double std = stds[i] == 0 ? 1 : stds[i];
            z += weights[i] * (vector[i] - means[i]) / std;
        }
        return z;
    }

    /**
     * 模型覆盖了当前特征集的多少维，以及缺哪些维。
     * <p>
     * 旧模型（11 维）在 15 维特征集下会返回 4 个缺失维度，模型卡据此提示"需重新训练"，
     * 而不是让新维度静默失效、对外仍宣称用了多模态特征。
     */
    public Map<String, Object> featureCoverage() {
        List<String> missing = new ArrayList<>();
        int covered = 0;
        if (weights == null || featureKeys == null || featureKeys.isEmpty()) {
            // 无 featureKeys 时按位置推断：前 N 维视为已覆盖
            covered = weights == null ? 0 : Math.min(weights.length, RiskFeatures.size());
            for (int i = covered; i < RiskFeatures.size(); i++) {
                missing.add(RiskFeatures.KEYS.get(i));
            }
        } else {
            for (String key : RiskFeatures.KEYS) {
                if (featureKeys.contains(key)) {
                    covered++;
                } else {
                    missing.add(key);
                }
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("featureSetVersion", RiskFeatures.VERSION);
        data.put("total", RiskFeatures.size());
        data.put("covered", covered);
        data.put("missing", missing);
        data.put("complete", missing.isEmpty());
        return data;
    }

    private double sigmoid(double z) {
        if (z >= 0) {
            return 1 / (1 + Math.exp(-z));
        }
        double exp = Math.exp(z);
        return exp / (1 + exp);
    }

    /**
     * 单条样本的局部可解释：把 log-odds 拆成各特征贡献（wᵢ × zᵢ）。
     * <p>
     * 正贡献推高漏服风险，负贡献拉低风险，按绝对贡献降序返回，供前端展示"为什么高风险"。
     *
     * @return 每个特征一项，至少包含 key/name/value/contribution/impact
     */
    public List<Map<String, Object>> explain(RiskFeatures features) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (weights == null || means == null || stds == null || features == null) {
            return items;
        }
        double[] vector = features.toVector();
        boolean byKey = featureKeys != null && !featureKeys.isEmpty()
                && featureKeys.size() == weights.length;
        for (int i = 0; i < weights.length; i++) {
            String key = byKey ? featureKeys.get(i)
                    : (i < RiskFeatures.KEYS.size() ? RiskFeatures.KEYS.get(i) : "feature" + i);
            int index = RiskFeatures.KEYS.indexOf(key);
            if (index < 0 || index >= vector.length) {
                continue;
            }
            double std = stds[i] == 0 ? 1 : stds[i];
            double contribution = weights[i] * (vector[index] - means[i]) / std;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", key);
            item.put("name", RiskFeatures.nameOf(key));
            int position = RiskFeatures.KEYS.indexOf(key);
            item.put("modality", position >= 0 ? RiskFeatures.MODALITIES.get(position) : "behavior");
            item.put("value", round(vector[index]));
            item.put("weight", round(weights[i], 4));
            item.put("contribution", round(contribution, 3));
            item.put("impact", contribution >= 0 ? "提高风险" : "降低风险");
            items.add(item);
        }
        items.sort(Comparator.comparingDouble(
                (Map<String, Object> item) -> Math.abs((Double) item.get("contribution"))).reversed());
        return items;
    }

    private double round(double value) {
        return Math.round(value * 100) / 100.0;
    }

    private double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }

    @Data
    public static class Dataset {
        private int total;
        private int positives;
        private int negatives;
        private int trainSize;
        private int calibrationSize;
        private int testSize;
        private double positiveRate;
    }

    /** 概率校准对比：校准前后的 Brier 分数、期望校准误差与分档曲线 */
    @Data
    public static class Calibration {
        private String method = "Platt scaling";
        private int calibrationSize;
        private double brierBefore;
        private double brierAfter;
        private double eceBefore;
        private double eceAfter;
        private List<CalibrationPoint> curve = new ArrayList<>();
    }

    @Data
    public static class CalibrationPoint {
        private String range;
        private int count;
        private Double predictedMean;
        private Double actualRate;
    }

    /** 5 折分层交叉验证：均值、标准差与每折明细 */
    @Data
    public static class CrossValidation {
        /** true = 折按老人分组（评估对新老人的泛化）；false = 随机分层折（指标偏乐观） */
        private boolean grouped;
        /** 折构造方式的人话说明，直接展示给评审/运营 */
        private String splitNote;
        private int groups;
        private int folds;
        private double meanAuc;
        private double stdAuc;
        private double minAuc;
        private double maxAuc;
        private double meanRecall;
        private double meanF1;
        private List<FoldResult> details = new ArrayList<>();
    }

    @Data
    public static class FoldResult {
        private int fold;
        private int trainSize;
        private int testSize;
        private int positives;
        private double auc;
        private double recall;
        private double f1;
    }

    @Data
    public static class Metrics {
        private double auc;
        private double accuracy;
        private double precision;
        private double recall;
        private double f1;
        private double specificity;
        private int tp;
        private int fp;
        private int tn;
        private int fn;
        private double threshold;
    }

    @Data
    public static class RocPoint {
        private double threshold;
        private double tpr;
        private double fpr;

        public RocPoint() {
        }

        public RocPoint(double threshold, double tpr, double fpr) {
            this.threshold = threshold;
            this.tpr = tpr;
            this.fpr = fpr;
        }
    }

    @Data
    public static class Importance {
        private String key;
        private String name;
        private double weight;
        private double importance;
        private String direction;
    }

    @Data
    public static class LossPoint {
        private int epoch;
        private double loss;

        public LossPoint() {
        }

        public LossPoint(int epoch, double loss) {
            this.epoch = epoch;
            this.loss = loss;
        }
    }
}
