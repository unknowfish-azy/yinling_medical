package com.example.ylysh.ml.reminder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 规则基线指标评估器（纯函数，可复现）。
 * <p>
 * 与路线图 5.5 的口径一致：正例稀少时以 PR-AUC 为主、ROC-AUC 仅作参考；
 * 同时输出 False Alarm Rate（误报成本）。所有指标在固定样本集上重复运行结果一致。
 */
public final class RuleBaselineEvaluator {

    /** 单个阈值下的分类指标 */
    public record Metrics(int total, int tp, int fp, int tn, int fn,
                          double precision, double recall, double f1,
                          double accuracy, double specificity, double falseAlarmRate,
                          double threshold) {

        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("total", total);
            data.put("tp", tp);
            data.put("fp", fp);
            data.put("tn", tn);
            data.put("fn", fn);
            data.put("precision", round(precision));
            data.put("recall", round(recall));
            data.put("f1", round(f1));
            data.put("accuracy", round(accuracy));
            data.put("specificity", round(specificity));
            data.put("falseAlarmRate", round(falseAlarmRate));
            data.put("threshold", threshold);
            return data;
        }
    }

    /** 全量评估报告 */
    public record Report(String ruleSetVersion, int total, int positives, int negatives,
                         double positiveRate, Metrics atDefaultThreshold,
                         Metrics bestF1, double bestThreshold,
                         double prAuc, double rocAuc,
                         List<Map<String, Object>> thresholdSweep,
                         Map<String, Object> labelSourceDistribution) {

        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("ruleSetVersion", ruleSetVersion);
            data.put("total", total);
            data.put("positives", positives);
            data.put("negatives", negatives);
            data.put("positiveRate", round(positiveRate));
            data.put("atDefaultThreshold", atDefaultThreshold.toMap());
            data.put("bestF1", bestF1.toMap());
            data.put("bestThreshold", bestThreshold);
            data.put("prAuc", round(prAuc));
            data.put("rocAuc", round(rocAuc));
            data.put("thresholdSweep", thresholdSweep);
            data.put("labelSourceDistribution", labelSourceDistribution);
            return data;
        }
    }

    private RuleBaselineEvaluator() {
    }

    /** 在指定阈值下计算指标 */
    public static Metrics evaluate(List<ReminderSample> samples, ReminderRuleBaseline baseline,
                                   double threshold) {
        if (samples == null || samples.isEmpty()) {
            throw new IllegalArgumentException("样本集为空，无法评估");
        }
        int tp = 0;
        int fp = 0;
        int tn = 0;
        int fn = 0;
        for (ReminderSample sample : samples) {
            RuleDecision decision = baseline.evaluate(sample.context());
            boolean predicted = decision.score() >= threshold && decision.predictedUnresponsive();
            if (sample.positive() && predicted) {
                tp++;
            } else if (!sample.positive() && predicted) {
                fp++;
            } else if (!sample.positive()) {
                tn++;
            } else {
                fn++;
            }
        }
        return buildMetrics(samples.size(), tp, fp, tn, fn, threshold);
    }

    /** 全量评估：默认阈值指标 + 阈值扫描 + PR-AUC/ROC-AUC + 标签来源分布 */
    public static Report evaluateAll(List<ReminderSample> samples, ReminderRuleBaseline baseline) {
        if (samples == null || samples.isEmpty()) {
            throw new IllegalArgumentException("样本集为空，无法评估");
        }
        int positives = (int) samples.stream().filter(ReminderSample::positive).count();
        int negatives = samples.size() - positives;
        if (positives == 0 || negatives == 0) {
            throw new IllegalStateException("样本集只包含单一类别，无法评估泛化指标");
        }

        List<Double> scores = new ArrayList<>();
        for (ReminderSample sample : samples) {
            scores.add(baseline.evaluate(sample.context()).score());
        }

        List<Map<String, Object>> sweep = new ArrayList<>();
        Metrics bestF1 = null;
        double bestThreshold = baseline.ruleSet().threshold();
        // 阈值扫描：0.05 步长，覆盖 0.05~0.95
        for (int step = 1; step <= 19; step++) {
            double threshold = step * 0.05;
            Metrics metrics = evaluate(samples, baseline, threshold);
            sweep.add(metrics.toMap());
            if (bestF1 == null || metrics.f1() > bestF1.f1()) {
                bestF1 = metrics;
                bestThreshold = threshold;
            }
        }

        Metrics atDefault = evaluate(samples, baseline, baseline.ruleSet().threshold());
        double prAuc = prAuc(scores, samples);
        double rocAuc = rocAuc(scores, samples);

        Map<String, Object> sources = new LinkedHashMap<>();
        for (String source : ReminderSample.SOURCES) {
            long count = samples.stream().filter(s -> source.equals(s.labelSource())).count();
            sources.put(source, (int) count);
        }

        return new Report(baseline.ruleSet().version(), samples.size(), positives, negatives,
                (double) positives / samples.size(), atDefault, bestF1, bestThreshold,
                prAuc, rocAuc, sweep, sources);
    }

    private static Metrics buildMetrics(int total, int tp, int fp, int tn, int fn,
                                        double threshold) {
        double precision = tp + fp == 0 ? 0 : (double) tp / (tp + fp);
        double recall = tp + fn == 0 ? 0 : (double) tp / (tp + fn);
        double f1 = precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall);
        double accuracy = (double) (tp + tn) / total;
        double specificity = tn + fp == 0 ? 0 : (double) tn / (tn + fp);
        double falseAlarmRate = fp + tn == 0 ? 0 : (double) fp / (fp + tn);
        return new Metrics(total, tp, fp, tn, fn, precision, recall, f1,
                accuracy, specificity, falseAlarmRate, threshold);
    }

    /** 分数与样本的排序单元，避免依赖对象相等性 */
    private record Scored(ReminderSample sample, double score) {
    }

    private static List<Scored> scored(List<Double> scores, List<ReminderSample> samples,
                                           boolean descending) {
        List<Scored> list = new ArrayList<>(samples.size());
        for (int i = 0; i < samples.size(); i++) {
            list.add(new Scored(samples.get(i), scores.get(i)));
        }
        Comparator<Scored> comparator = Comparator.comparingDouble(Scored::score);
        list.sort(descending ? comparator.reversed() : comparator);
        return list;
    }

    /**
     * PR 曲线下面积：按分数降序扫描，用 recall 增量 × 当前 precision 累加。
     * 正例稀少时比 ROC-AUC 更能反映可用性。
     */
    static double prAuc(List<Double> scores, List<ReminderSample> samples) {
        List<Scored> sorted = scored(scores, samples, true);
        int totalPositive = (int) samples.stream().filter(ReminderSample::positive).count();
        int tp = 0;
        int fp = 0;
        double area = 0;
        double previousRecall = 0;
        for (Scored item : sorted) {
            if (item.sample().positive()) {
                tp++;
            } else {
                fp++;
            }
            double recall = (double) tp / totalPositive;
            double precision = (double) tp / (tp + fp);
            area += (recall - previousRecall) * precision;
            previousRecall = recall;
        }
        return area;
    }

    /** ROC-AUC（Mann-Whitney U），仅作补充参考；升序排列使正例 rank 越大越优 */
    static double rocAuc(List<Double> scores, List<ReminderSample> samples) {
        List<Scored> sorted = scored(scores, samples, false);
        int positives = (int) samples.stream().filter(ReminderSample::positive).count();
        int negatives = samples.size() - positives;
        long rankSum = 0;
        long rank = 1;
        for (Scored item : sorted) {
            if (item.sample().positive()) {
                rankSum += rank;
            }
            rank++;
        }
        return (double) (rankSum - (long) positives * (positives + 1) / 2) / (positives * negatives);
    }

    private static double round(double value) {
        return Math.round(value * 10000) / 10000.0;
    }
}
