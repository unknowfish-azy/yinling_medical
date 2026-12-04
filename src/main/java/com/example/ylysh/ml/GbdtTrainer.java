package com.example.ylysh.ml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 纯 Java 实现的梯度提升树桩（GBDT-stump），用于与逻辑回归做选型对比。
 * <p>
 * 每轮训练一棵深度为 1 的决策树（树桩），拟合当前预测的负梯度；
 * 叶子值采用牛顿近似 Σr / (Σp(1−p) + λ)，学习率 0.1，共 60 轮。
 * 该实现只用于离线对比实验，不参与线上推理，避免引入额外依赖。
 */
public class GbdtTrainer {

    private static final int ROUNDS = 60;
    private static final double LEARNING_RATE = 0.1;
    private static final double L2 = 1.0;
    private static final int CANDIDATE_SPLITS = 12;
    private static final long SEED = 2026L;

    /**
     * 分层 5 折交叉验证，返回与模型卡一致的对比指标。
     */
    public Map<String, Object> crossValidate(List<RiskSample> samples, int folds) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (samples == null || samples.size() < 20
                || samples.stream().noneMatch(sample -> sample.label() == 1)
                || samples.stream().noneMatch(sample -> sample.label() == 0)) {
            result.put("available", false);
            result.put("note", "样本或类别不足，已跳过 GBDT 对比实验");
            return result;
        }
        int positives = (int) samples.stream().filter(sample -> sample.label() == 1).count();
        int negatives = samples.size() - positives;
        int usableFolds = Math.min(folds, Math.min(positives, negatives));
        if (usableFolds < 2) {
            result.put("available", false);
            result.put("note", "正负样本不足以做交叉验证对比");
            return result;
        }
        List<RiskSample> positivesList = new ArrayList<>();
        List<RiskSample> negativesList = new ArrayList<>();
        for (RiskSample sample : samples) {
            (sample.label() == 1 ? positivesList : negativesList).add(sample);
        }
        Random random = new Random(SEED);
        Collections.shuffle(positivesList, random);
        Collections.shuffle(negativesList, random);

        List<Double> aucs = new ArrayList<>();
        List<Double> recalls = new ArrayList<>();
        List<Double> calibratedRecalls = new ArrayList<>();
        List<Double> precisionAtK = new ArrayList<>();
        List<Double> briers = new ArrayList<>();
        List<Map<String, Object>> details = new ArrayList<>();
        for (int fold = 0; fold < usableFolds; fold++) {
            List<RiskSample> train = new ArrayList<>();
            List<RiskSample> test = new ArrayList<>();
            for (int i = 0; i < positivesList.size(); i++) {
                (i % usableFolds == fold ? test : train).add(positivesList.get(i));
            }
            for (int i = 0; i < negativesList.size(); i++) {
                (i % usableFolds == fold ? test : train).add(negativesList.get(i));
            }
            // 训练折内部再留出一部分做 Platt 校准，测试折全程不参与拟合
            List<RiskSample> fitSamples = new ArrayList<>();
            List<RiskSample> calibrationSamples = new ArrayList<>();
            splitCalibration(train, fitSamples, calibrationSamples);
            Model model = fit(fitSamples);
            double[] platt = fitPlatt(calibrationSamples, model);
            List<Double> rawScores = new ArrayList<>();
            List<Double> scores = new ArrayList<>();
            List<Integer> labels = new ArrayList<>();
            for (RiskSample sample : test) {
                double z = model.raw(sample.features());
                rawScores.add(sigmoid(z));
                scores.add(sigmoid(platt[0] * z + platt[1]));
                labels.add(sample.label());
            }
            double auc = auc(labels, rawScores);
            double recall = recall(labels, rawScores, 0.5);
            double calibratedRecall = recall(labels, scores, 0.5);
            int positivesInTest = (int) labels.stream().filter(label -> label == 1).count();
            double precisionK = precisionAtK(labels, scores, positivesInTest);
            aucs.add(auc);
            recalls.add(recall);
            calibratedRecalls.add(calibratedRecall);
            precisionAtK.add(precisionK);
            briers.add(brier(scores, labels));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("fold", fold + 1);
            detail.put("testSize", test.size());
            detail.put("auc", round(auc, 4));
            detail.put("recall", round(recall, 4));
            detail.put("recallCalibrated", round(calibratedRecall, 4));
            detail.put("precisionAtK", round(precisionK, 4));
            details.add(detail);
        }
        result.put("available", true);
        result.put("algorithm", "GBDT-stump（60 轮，深度 1）+ Platt 校准");
        result.put("meanAuc", round(mean(aucs), 4));
        result.put("stdAuc", round(std(aucs), 4));
        result.put("minAuc", round(Collections.min(aucs), 4));
        result.put("maxAuc", round(Collections.max(aucs), 4));
        result.put("meanRecall", round(mean(recalls), 4));
        result.put("meanRecallCalibrated", round(mean(calibratedRecalls), 4));
        result.put("meanPrecisionAtK", round(mean(precisionAtK), 4));
        result.put("meanBrier", round(mean(briers), 4));
        result.put("calibration", "Platt scaling（训练折内部留出校准集拟合 a/b）");
        result.put("folds", usableFolds);
        result.put("details", details);
        result.put("note", "树桩输出经 Platt 校准后与逻辑回归同口径对比；precision@k 取分数最高的 k 个样本（k=测试折正样本数），更贴近实际预警名单");
        return result;
    }

    /** 训练折内部按 8:2 分层留出校准集，正负样本过少时直接用全部数据拟合 */
    private void splitCalibration(List<RiskSample> train, List<RiskSample> fitSamples,
                                  List<RiskSample> calibrationSamples) {
        List<RiskSample> positives = new ArrayList<>();
        List<RiskSample> negatives = new ArrayList<>();
        for (RiskSample sample : train) {
            (sample.label() == 1 ? positives : negatives).add(sample);
        }
        if (positives.size() < 8 || negatives.size() < 8) {
            fitSamples.addAll(train);
            return;
        }
        Random random = new Random(SEED + 3);
        Collections.shuffle(positives, random);
        Collections.shuffle(negatives, random);
        int positiveCalibration = Math.max(1, (int) Math.round(positives.size() * 0.2));
        int negativeCalibration = Math.max(1, (int) Math.round(negatives.size() * 0.2));
        calibrationSamples.addAll(positives.subList(0, positiveCalibration));
        calibrationSamples.addAll(negatives.subList(0, negativeCalibration));
        fitSamples.addAll(positives.subList(positiveCalibration, positives.size()));
        fitSamples.addAll(negatives.subList(negativeCalibration, negatives.size()));
    }

    /** 在一维 logit 上拟合 Platt 参数，使输出概率更接近真实漏服率 */
    private double[] fitPlatt(List<RiskSample> samples, Model model) {
        if (samples == null || samples.size() < 5
                || samples.stream().noneMatch(sample -> sample.label() == 1)
                || samples.stream().noneMatch(sample -> sample.label() == 0)) {
            return new double[]{1.0, 0.0};
        }
        double a = 1;
        double b = 0;
        double learningRate = 0.08;
        for (int epoch = 0; epoch < 300; epoch++) {
            double gradientA = 0;
            double gradientB = 0;
            for (RiskSample sample : samples) {
                double z = model.raw(sample.features());
                double predicted = sigmoid(a * z + b);
                double error = predicted - sample.label();
                gradientA += error * z;
                gradientB += error;
            }
            a -= learningRate * (gradientA / samples.size() + 1e-4 * a);
            b -= learningRate * gradientB / samples.size();
        }
        return new double[]{Math.max(0.05, Math.min(10, a)), b};
    }

    /** precision@k：取分数最高的 k 个样本，计算其中真实漏服的比例 */
    private double precisionAtK(List<Integer> labels, List<Double> scores, int k) {
        if (k <= 0 || labels.isEmpty()) {
            return 0;
        }
        List<Integer> index = new ArrayList<>();
        for (int i = 0; i < scores.size(); i++) {
            index.add(i);
        }
        index.sort((left, right) -> Double.compare(scores.get(right), scores.get(left)));
        int hits = 0;
        for (int i = 0; i < Math.min(k, index.size()); i++) {
            hits += labels.get(index.get(i));
        }
        return hits * 1.0 / Math.min(k, index.size());
    }

    private double brier(List<Double> scores, List<Integer> labels) {
        double sum = 0;
        for (int i = 0; i < scores.size(); i++) {
            double diff = scores.get(i) - labels.get(i);
            sum += diff * diff;
        }
        return scores.isEmpty() ? 0 : sum / scores.size();
    }

    private Model fit(List<RiskSample> train) {
        double[] scores = new double[train.size()];
        double positives = train.stream().filter(sample -> sample.label() == 1).count();
        double negatives = train.size() - positives;
        double bias = Math.log((positives + 1) / (negatives + 1));
        for (int i = 0; i < scores.length; i++) {
            scores[i] = bias;
        }
        List<Stump> stumps = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            double[] residuals = new double[train.size()];
            double[] hessians = new double[train.size()];
            for (int i = 0; i < train.size(); i++) {
                double predicted = sigmoid(scores[i]);
                residuals[i] = train.get(i).label() - predicted;
                hessians[i] = Math.max(1e-6, predicted * (1 - predicted));
            }
            Stump best = null;
            double bestGain = -1;
            for (int feature = 0; feature < RiskFeatures.size(); feature++) {
                double[] values = new double[train.size()];
                for (int i = 0; i < train.size(); i++) {
                    values[i] = train.get(i).features().toVector()[feature];
                }
                double[] thresholds = candidates(values);
                for (double threshold : thresholds) {
                    double leftR = 0;
                    double leftH = 0;
                    int leftCount = 0;
                    double rightR = 0;
                    double rightH = 0;
                    int rightCount = 0;
                    for (int i = 0; i < train.size(); i++) {
                        if (values[i] <= threshold) {
                            leftR += residuals[i];
                            leftH += hessians[i];
                            leftCount++;
                        } else {
                            rightR += residuals[i];
                            rightH += hessians[i];
                            rightCount++;
                        }
                    }
                    if (leftCount < 5 || rightCount < 5) {
                        continue;
                    }
                    double gain = leftR * leftR / (leftH + L2) + rightR * rightR / (rightH + L2);
                    if (gain > bestGain) {
                        bestGain = gain;
                        best = new Stump(feature, threshold, leftR / (leftH + L2), rightR / (rightH + L2));
                    }
                }
            }
            if (best == null) {
                break;
            }
            stumps.add(best);
            for (int i = 0; i < train.size(); i++) {
                scores[i] += LEARNING_RATE * best.leaf(train.get(i).features());
            }
        }
        return new Model(bias, stumps);
    }

    /** 在当前特征分布上取等频候选切分点，避免人为设定阈值 */
    private double[] candidates(double[] values) {
        double[] sorted = values.clone();
        java.util.Arrays.sort(sorted);
        int count = Math.min(CANDIDATE_SPLITS, Math.max(1, sorted.length - 1));
        double[] thresholds = new double[count];
        for (int i = 0; i < count; i++) {
            int index = Math.min(sorted.length - 1, (int) Math.round((i + 1.0) / (count + 1.0) * sorted.length));
            thresholds[i] = sorted[index];
        }
        return thresholds;
    }

    private double auc(List<Integer> labels, List<Double> scores) {
        int positives = 0;
        int negatives = 0;
        for (int label : labels) {
            if (label == 1) {
                positives++;
            } else {
                negatives++;
            }
        }
        if (positives == 0 || negatives == 0) {
            return 0.5;
        }
        double sum = 0;
        for (int i = 0; i < labels.size(); i++) {
            if (labels.get(i) != 1) {
                continue;
            }
            for (int j = 0; j < labels.size(); j++) {
                if (labels.get(j) == 0) {
                    sum += Double.compare(scores.get(i), scores.get(j)) > 0 ? 1
                            : Double.compare(scores.get(i), scores.get(j)) == 0 ? 0.5 : 0;
                }
            }
        }
        return sum / (positives * (double) negatives);
    }

    private double recall(List<Integer> labels, List<Double> scores, double threshold) {
        int tp = 0;
        int fn = 0;
        for (int i = 0; i < labels.size(); i++) {
            if (labels.get(i) == 1) {
                if (scores.get(i) >= threshold) {
                    tp++;
                } else {
                    fn++;
                }
            }
        }
        return tp + fn == 0 ? 0 : tp * 1.0 / (tp + fn);
    }

    private double sigmoid(double z) {
        if (z >= 0) {
            return 1 / (1 + Math.exp(-z));
        }
        double exp = Math.exp(z);
        return exp / (1 + exp);
    }

    private double mean(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    private double std(List<Double> values) {
        if (values.size() < 2) {
            return 0;
        }
        double mean = mean(values);
        return Math.sqrt(values.stream()
                .mapToDouble(value -> (value - mean) * (value - mean))
                .sum() / (values.size() - 1));
    }

    private double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }

    private record Stump(int feature, double threshold, double leftValue, double rightValue) {
        private double leaf(RiskFeatures features) {
            return features.toVector()[feature] <= threshold ? leftValue : rightValue;
        }
    }

    private static class Model {
        private final double bias;
        private final List<Stump> stumps;

        private Model(double bias, List<Stump> stumps) {
            this.bias = bias;
            this.stumps = stumps;
        }

        private double predict(RiskFeatures features) {
            return 1 / (1 + Math.exp(-raw(features)));
        }

        /** 返回未过 sigmoid 的原始 logit，供 Platt 校准使用 */
        private double raw(RiskFeatures features) {
            double z = bias;
            for (Stump stump : stumps) {
                z += LEARNING_RATE * stump.leaf(features);
            }
            return z;
        }
    }
}
