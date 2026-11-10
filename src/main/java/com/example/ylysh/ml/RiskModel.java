package com.example.ylysh.ml;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 已训练的风险模型产物（可直接序列化为 JSON 模型文件）。
 * <p>
 * 推理公式：z = bias + Σ weight[i] × (x[i] − mean[i]) / std[i]，p = sigmoid(z)。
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

    /** 判定阈值（按测试集 F1 最优选出，仅用于风险打标） */
    private double threshold;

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

    /** 对单条特征向量做推理，返回 0~1 的漏服概率 */
    public double predict(RiskFeatures features) {
        if (weights == null || means == null || stds == null) {
            return -1;
        }
        double[] vector = features.toVector();
        double z = bias;
        for (int i = 0; i < weights.length && i < vector.length; i++) {
            double std = stds[i] == 0 ? 1 : stds[i];
            z += weights[i] * (vector[i] - means[i]) / std;
        }
        return 1.0 / (1.0 + Math.exp(-z));
    }

    @Data
    public static class Dataset {
        private int total;
        private int positives;
        private int negatives;
        private int trainSize;
        private int testSize;
        private double positiveRate;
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
