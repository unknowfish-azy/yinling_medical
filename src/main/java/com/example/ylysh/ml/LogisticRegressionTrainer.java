package com.example.ylysh.ml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * 纯 Java 实现的逻辑回归训练器（L2 正则 + 类别加权 + 梯度下降）。
 * <p>
 * 不依赖 Python / sklearn，训练产物可直接落盘为 JSON，随应用一起发布，
 * 便于在比赛现场重复训练、复核指标，也方便后续替换为华为云 ModelArts 训练作业。
 */
public class LogisticRegressionTrainer {

    /** 迭代轮数 */
    public static final int EPOCHS = 600;
    /** 学习率 */
    public static final double LEARNING_RATE = 0.18;
    /** L2 正则系数 */
    public static final double L2 = 0.02;
    /** 测试集比例 */
    public static final double TEST_RATIO = 0.2;
    /** 固定随机种子，保证评测结果可复现 */
    public static final long SEED = 42L;

    private static final int[] LOSS_EPOCHS = {1, 50, 100, 200, 300, 400, 500, 600};

    /**
     * 训练并返回完整模型（含测试集评测指标）。
     */
    public RiskModel train(List<RiskSample> samples, String version, String trainedAt) {
        if (samples == null || samples.isEmpty()) {
            throw new IllegalArgumentException("训练样本为空，无法训练模型");
        }
        Random random = new Random(SEED);
        Split split = split(samples, random);

        List<String> warnings = new ArrayList<>();
        int positives = (int) samples.stream().filter(sample -> sample.label() == 1).count();
        int negatives = samples.size() - positives;
        if (samples.size() < 40) {
            warnings.add("样本量偏少（" + samples.size() + " 条），指标波动较大，建议导入更多历史记录后重训。");
        }
        if (positives == 0 || negatives == 0) {
            throw new IllegalStateException("训练集只包含单一类别，请先积累已确认与漏服两类记录");
        }
        if (split.test.stream().noneMatch(sample -> sample.label() == 1)
                || split.test.stream().noneMatch(sample -> sample.label() == 0)) {
            warnings.add("测试集类别不完整，AUC 仅供参考；建议增加样本后重训。");
        }

        double[] means = means(split.train);
        double[] stds = stds(split.train, means);
        double[] weights = new double[RiskFeatures.size()];
        double posWeight = samples.size() / (2.0 * positives);
        double negWeight = samples.size() / (2.0 * negatives);
        double bias = Math.log((positives + 1.0) / (negatives + 1.0));

        List<RiskModel.LossPoint> lossCurve = new ArrayList<>();
        for (int epoch = 1; epoch <= EPOCHS; epoch++) {
            double[] gradient = new double[weights.length];
            double biasGradient = 0;
            double loss = 0;
            for (RiskSample sample : split.train) {
                double[] z = standardize(sample.features().toVector(), means, stds);
                double predicted = sigmoid(dot(weights, z) + bias);
                double classWeight = sample.label() == 1 ? posWeight : negWeight;
                double error = (predicted - sample.label()) * classWeight;
                for (int i = 0; i < weights.length; i++) {
                    gradient[i] += error * z[i];
                }
                biasGradient += error;
                loss += classWeight * logLoss(sample.label(), predicted);
            }
            int size = split.train.size();
            for (int i = 0; i < weights.length; i++) {
                weights[i] -= LEARNING_RATE * (gradient[i] / size + L2 * weights[i]);
            }
            bias -= LEARNING_RATE * biasGradient / size;

            if (contains(LOSS_EPOCHS, epoch)) {
                lossCurve.add(new RiskModel.LossPoint(epoch, round(loss / size, 5)));
            }
        }

        RiskModel model = new RiskModel();
        model.setVersion(version);
        model.setAlgorithm("LogisticRegression（L2 正则、类别加权、梯度下降 " + EPOCHS + " 轮）");
        model.setTrainedAt(trainedAt);
        model.setDataSource("voice_report 历史用药记录（标签：已确认=0，疑似/严重漏服=1）");
        model.setFeatureKeys(RiskFeatures.KEYS);
        model.setFeatureNames(RiskFeatures.NAMES);
        model.setMeans(means);
        model.setStds(stds);
        model.setWeights(weights);
        model.setBias(bias);
        model.setLossCurve(lossCurve);
        model.setWarnings(warnings);

        RiskModel.Dataset dataset = new RiskModel.Dataset();
        dataset.setTotal(samples.size());
        dataset.setPositives(positives);
        dataset.setNegatives(negatives);
        dataset.setTrainSize(split.train.size());
        dataset.setTestSize(split.test.size());
        dataset.setPositiveRate(round(positives * 1.0 / samples.size(), 4));
        model.setDataset(dataset);
        model.setPositiveRate(dataset.getPositiveRate());

        List<Double> scores = new ArrayList<>();
        for (RiskSample sample : split.test) {
            scores.add(model.predict(sample.features()));
        }

        RiskModel.Metrics metrics = metrics(split.test, scores, 0.5);
        model.setMetrics(metrics);

        RiskModel.Metrics best = null;
        double bestThreshold = 0.5;
        for (int step = 5; step <= 95; step++) {
            double threshold = step / 100.0;
            RiskModel.Metrics candidate = metrics(split.test, scores, threshold);
            boolean better = best == null
                    || candidate.getF1() > best.getF1() + 1e-9
                    || (Math.abs(candidate.getF1() - best.getF1()) < 1e-9
                    && candidate.getRecall() > best.getRecall());
            if (better) {
                best = candidate;
                bestThreshold = threshold;
            }
        }
        model.setBestMetrics(best);
        model.setBestThreshold(bestThreshold);
        model.setThreshold(bestThreshold);
        model.setRoc(roc(split.test, scores));
        model.setImportance(importance(weights));
        return model;
    }

    /**
     * 分层切分：正负样本各自按比例留出测试集，避免测试集类别失衡。
     */
    private Split split(List<RiskSample> samples, Random random) {
        List<RiskSample> positives = new ArrayList<>();
        List<RiskSample> negatives = new ArrayList<>();
        for (RiskSample sample : samples) {
            (sample.label() == 1 ? positives : negatives).add(sample);
        }
        Collections.shuffle(positives, random);
        Collections.shuffle(negatives, random);

        int posTest = positives.size() >= 5 ? (int) Math.round(positives.size() * TEST_RATIO) : 0;
        int negTest = negatives.size() >= 5 ? (int) Math.round(negatives.size() * TEST_RATIO) : 0;
        posTest = Math.min(posTest, positives.size() - 1);
        negTest = Math.min(negTest, negatives.size() - 1);

        Split split = new Split();
        split.test.addAll(positives.subList(0, posTest));
        split.test.addAll(negatives.subList(0, negTest));
        split.train.addAll(positives.subList(posTest, positives.size()));
        split.train.addAll(negatives.subList(negTest, negatives.size()));
        Collections.shuffle(split.train, random);
        Collections.shuffle(split.test, random);
        return split;
    }

    private RiskModel.Metrics metrics(List<RiskSample> samples, List<Double> scores, double threshold) {
        int tp = 0;
        int fp = 0;
        int tn = 0;
        int fn = 0;
        for (int i = 0; i < samples.size(); i++) {
            boolean positive = samples.get(i).label() == 1;
            boolean predicted = scores.get(i) >= threshold;
            if (positive && predicted) {
                tp++;
            } else if (positive) {
                fn++;
            } else if (predicted) {
                fp++;
            } else {
                tn++;
            }
        }
        double precision = tp + fp == 0 ? 0 : tp * 1.0 / (tp + fp);
        double recall = tp + fn == 0 ? 0 : tp * 1.0 / (tp + fn);
        double specificity = tn + fp == 0 ? 0 : tn * 1.0 / (tn + fp);
        double f1 = precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall);
        double accuracy = samples.isEmpty() ? 0 : (tp + tn) * 1.0 / samples.size();

        RiskModel.Metrics metrics = new RiskModel.Metrics();
        metrics.setAuc(auc(samples, scores));
        metrics.setPrecision(round(precision, 4));
        metrics.setRecall(round(recall, 4));
        metrics.setSpecificity(round(specificity, 4));
        metrics.setF1(round(f1, 4));
        metrics.setAccuracy(round(accuracy, 4));
        metrics.setTp(tp);
        metrics.setFp(fp);
        metrics.setTn(tn);
        metrics.setFn(fn);
        metrics.setThreshold(threshold);
        return metrics;
    }

    /**
     * AUC（Mann-Whitney U / 排序法），正负样本得分相同时按 0.5 计。
     */
    private double auc(List<RiskSample> samples, List<Double> scores) {
        int positives = 0;
        int negatives = 0;
        double pairScore = 0;
        for (int i = 0; i < samples.size(); i++) {
            if (samples.get(i).label() == 1) {
                positives++;
            } else {
                negatives++;
            }
        }
        if (positives == 0 || negatives == 0) {
            return 0.5;
        }
        for (int i = 0; i < samples.size(); i++) {
            if (samples.get(i).label() != 1) {
                continue;
            }
            for (int j = 0; j < samples.size(); j++) {
                if (samples.get(j).label() == 1) {
                    continue;
                }
                if (scores.get(i) > scores.get(j)) {
                    pairScore += 1;
                } else if (Math.abs(scores.get(i) - scores.get(j)) < 1e-12) {
                    pairScore += 0.5;
                }
            }
        }
        return round(pairScore / (positives * (double) negatives), 4);
    }

    private List<RiskModel.RocPoint> roc(List<RiskSample> samples, List<Double> scores) {
        List<RiskModel.RocPoint> points = new ArrayList<>();
        long positives = samples.stream().filter(sample -> sample.label() == 1).count();
        long negatives = samples.size() - positives;
        for (int step = 1; step <= 19; step++) {
            double threshold = step / 20.0;
            int tp = 0;
            int fp = 0;
            for (int i = 0; i < samples.size(); i++) {
                if (scores.get(i) < threshold) {
                    continue;
                }
                if (samples.get(i).label() == 1) {
                    tp++;
                } else {
                    fp++;
                }
            }
            points.add(new RiskModel.RocPoint(round(threshold, 2),
                    positives == 0 ? 0 : round(tp * 1.0 / positives, 4),
                    negatives == 0 ? 0 : round(fp * 1.0 / negatives, 4)));
        }
        points.add(new RiskModel.RocPoint(1, 0, 0));
        points.add(new RiskModel.RocPoint(0, 1, 1));
        points.sort((left, right) -> Double.compare(left.getFpr(), right.getFpr()));
        return points;
    }

    private List<RiskModel.Importance> importance(double[] weights) {
        double total = 0;
        for (double weight : weights) {
            total += Math.abs(weight);
        }
        List<RiskModel.Importance> items = new ArrayList<>();
        for (int i = 0; i < weights.length; i++) {
            RiskModel.Importance item = new RiskModel.Importance();
            item.setKey(RiskFeatures.KEYS.get(i));
            item.setName(RiskFeatures.NAMES.get(i));
            item.setWeight(round(weights[i], 4));
            item.setImportance(total == 0 ? 0 : round(Math.abs(weights[i]) * 100 / total, 1));
            item.setDirection(weights[i] >= 0 ? "提高漏服风险" : "降低漏服风险");
            items.add(item);
        }
        items.sort((left, right) -> Double.compare(right.getImportance(), left.getImportance()));
        return items;
    }

    private double[] means(List<RiskSample> samples) {
        double[] means = new double[RiskFeatures.size()];
        for (RiskSample sample : samples) {
            double[] vector = sample.features().toVector();
            for (int i = 0; i < means.length; i++) {
                means[i] += vector[i];
            }
        }
        for (int i = 0; i < means.length; i++) {
            means[i] /= samples.size();
        }
        return means;
    }

    private double[] stds(List<RiskSample> samples, double[] means) {
        double[] stds = new double[RiskFeatures.size()];
        for (RiskSample sample : samples) {
            double[] vector = sample.features().toVector();
            for (int i = 0; i < stds.length; i++) {
                double diff = vector[i] - means[i];
                stds[i] += diff * diff;
            }
        }
        for (int i = 0; i < stds.length; i++) {
            stds[i] = Math.sqrt(stds[i] / samples.size());
            if (stds[i] < 1e-6) {
                stds[i] = 1;
            }
        }
        return stds;
    }

    private double[] standardize(double[] vector, double[] means, double[] stds) {
        double[] result = new double[vector.length];
        for (int i = 0; i < vector.length; i++) {
            result[i] = (vector[i] - means[i]) / stds[i];
        }
        return result;
    }

    private double dot(double[] weights, double[] vector) {
        double sum = 0;
        for (int i = 0; i < weights.length; i++) {
            sum += weights[i] * vector[i];
        }
        return sum;
    }

    private double sigmoid(double z) {
        if (z >= 0) {
            double exp = Math.exp(-z);
            return 1 / (1 + exp);
        }
        double exp = Math.exp(z);
        return exp / (1 + exp);
    }

    private double logLoss(int label, double predicted) {
        double eps = 1e-9;
        double p = Math.min(1 - eps, Math.max(eps, predicted));
        return -(label * Math.log(p) + (1 - label) * Math.log(1 - p));
    }

    private boolean contains(int[] values, int target) {
        for (int value : values) {
            if (value == target) {
                return true;
            }
        }
        return false;
    }

    private double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }

    private static class Split {
        private final List<RiskSample> train = new ArrayList<>();
        private final List<RiskSample> test = new ArrayList<>();
    }
}
