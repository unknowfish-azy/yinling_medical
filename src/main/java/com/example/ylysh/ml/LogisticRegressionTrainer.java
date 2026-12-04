package com.example.ylysh.ml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * 纯 Java 实现的逻辑回归训练器（L2 正则 + 类别加权 + 梯度下降）。
 * <p>
 * 为避免"单次随机切分 + 测试集选阈值"带来的乐观偏差，训练流程升级为：
 * <ol>
 *   <li>三层切分：训练集 64% / 校准集 16% / 测试集 20%，测试集全程不参与拟合与调参；</li>
 *   <li>Platt scaling 校准：在校准集上拟合 a/b，使输出概率可用于 Brier/ECE 评估；</li>
 *   <li>阈值选择：仅在校准集上按 F1 选取，测试集只做最终报告；</li>
 *   <li>5 折分层交叉验证：报告 AUC 均值 ± 标准差，反映指标稳定性；</li>
 *   <li>多口径验证：分层随机、按老人分组留出、按时间外推，分别验证泛化能力；</li>
 *   <li>Bootstrap 重采样：给出测试集 AUC 的 95% 置信区间。</li>
 * </ol>
 * 不依赖 Python / sklearn，训练产物可直接落盘为 JSON，随应用一起发布。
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
    /** 训练集内部再留出的校准集比例 */
    public static final double CALIBRATION_RATIO = 0.2;
    /** 交叉验证折数 */
    public static final int CV_FOLDS = 5;
    /** Bootstrap 重采样次数 */
    public static final int BOOTSTRAP_ITERATIONS = 1000;
    /** 固定随机种子，保证评测结果可复现 */
    public static final long SEED = 42L;
    /** 可做「按老人分组」评估的最少老人数；少于该数时只能退化为随机切分并显式警告 */
    public static final int MIN_GROUPS = 4;

    private static final int[] LOSS_EPOCHS = {1, 50, 100, 200, 300, 400, 500, 600};

    /**
     * 训练并返回完整模型（含交叉验证、多口径验证、校准与置信区间）。
     */
    public RiskModel train(List<RiskSample> samples, String version, String trainedAt) {
        if (samples == null || samples.isEmpty()) {
            throw new IllegalArgumentException("训练样本为空，无法训练模型");
        }
        int positives = (int) samples.stream().filter(sample -> sample.label() == 1).count();
        int negatives = samples.size() - positives;
        if (positives == 0 || negatives == 0) {
            throw new IllegalStateException("训练集只包含单一类别，请先积累已确认与漏服两类记录");
        }

        List<String> warnings = new ArrayList<>();
        if (samples.size() < 40) {
            warnings.add("样本量偏少（" + samples.size() + " 条），指标波动较大，建议导入更多历史记录后重训。");
        }

        // 1. 外层切分：训练 + 测试，测试集全程不参与拟合、校准与阈值选择
        //    同一老人的记录高度自相关，若能按老人分组，优先分组切分（评估"对没见过的老人"是否有效）
        int elderCount = distinctElders(samples);
        boolean groupedPrimary = elderCount >= MIN_GROUPS;
        Split outer = groupedPrimary ? groupedSplit(samples, TEST_RATIO, new Random(SEED)) : null;
        if (outer == null || outer.test.isEmpty() || !bothClasses(outer.train) || !bothClasses(outer.test)) {
            outer = stratifiedSplit(samples, TEST_RATIO, new Random(SEED));
            groupedPrimary = false;
        }
        if (groupedPrimary) {
            warnings.add("外层切分按老人分组（" + elderCount
                    + " 位老人），测试集里的老人未参与训练，指标为「个体间」泛化。");
        } else {
            warnings.add("参与训练的老人仅 " + elderCount
                    + " 位（< " + MIN_GROUPS + "），无法按老人分组切分，"
                    + "当前指标含「同一老人跨集」的乐观偏差，不可外推为对新老人的效果。");
        }
        if (outer.test.isEmpty()) {
            warnings.add("测试集为空，已退化为全量训练，指标仅供内部参考。");
        }
        // 2. 训练集内部再切出校准集，用于 Platt 校准与阈值选择
        Split inner = groupedPrimary ? groupedSplit(outer.train, CALIBRATION_RATIO, new Random(SEED + 1)) : null;
        if (inner == null || inner.test.isEmpty() || !bothClasses(inner.train) || !bothClasses(inner.test)) {
            inner = stratifiedSplit(outer.train, CALIBRATION_RATIO, new Random(SEED + 1));
        }
        if (inner.train.isEmpty()) {
            inner.train.addAll(outer.train);
            inner.test.clear();
            warnings.add("校准集为空，已跳过概率校准，阈值回退为 0.5。");
        }

        // 3. 拟合最终模型参数（仅使用训练折）
        Fit fit = fit(inner.train);
        // 4. Platt 校准与阈值选择都只使用校准集
        double[] calibration = fitPlatt(inner.test, fit);
        double threshold = inner.test.isEmpty() ? 0.5 : selectThreshold(inner.test, fit, calibration, 0.5);
        if (!inner.test.isEmpty() && (inner.test.stream().noneMatch(sample -> sample.label() == 1)
                || inner.test.stream().noneMatch(sample -> sample.label() == 0))) {
            warnings.add("校准集类别不完整，校准参数与阈值可能不稳定。");
        }

        RiskModel model = new RiskModel();
        model.setVersion(version);
        model.setAlgorithm("LogisticRegression（L2 正则、类别加权、梯度下降 " + EPOCHS + " 轮）+ Platt 校准");
        model.setTrainedAt(trainedAt);
        model.setDataSource("voice_report 历史用药记录（标签：已确认=0，疑似/严重漏服=1）");
        model.setFeatureKeys(RiskFeatures.KEYS);
        model.setFeatureNames(RiskFeatures.NAMES);
        model.setMeans(fit.means);
        model.setStds(fit.stds);
        model.setWeights(fit.weights);
        model.setBias(fit.bias);
        model.setPsiEdges(fit.psiEdges);
        model.setCalibrationA(calibration[0]);
        model.setCalibrationB(calibration[1]);
        model.setLossCurve(fit.lossCurve);
        model.setThreshold(threshold);
        model.setBestThreshold(threshold);

        RiskModel.Dataset dataset = new RiskModel.Dataset();
        dataset.setTotal(samples.size());
        dataset.setPositives(positives);
        dataset.setNegatives(negatives);
        dataset.setTrainSize(inner.train.size());
        dataset.setCalibrationSize(inner.test.size());
        dataset.setTestSize(outer.test.size());
        dataset.setPositiveRate(round(positives * 1.0 / samples.size(), 4));
        model.setDataset(dataset);
        model.setPositiveRate(dataset.getPositiveRate());

        // 5. 测试集评估：全部使用校准后的概率，阈值来自校准集
        List<Double> testScores = new ArrayList<>();
        List<Integer> testLabels = new ArrayList<>();
        for (RiskSample sample : outer.test) {
            testScores.add(model.predict(sample.features()));
            testLabels.add(sample.label());
        }
        RiskModel.Metrics metrics = metrics(testLabels, testScores, 0.5);
        model.setMetrics(metrics);
        model.setBestMetrics(metrics(testLabels, testScores, threshold));

        // 6. Bootstrap 置信区间
        double[] ci = bootstrapAuc(testLabels, testScores);
        if (!Double.isNaN(ci[0])) {
            model.setAucCiLower(ci[0]);
            model.setAucCiUpper(ci[1]);
        }

        // 7. 校准前后对比（测试集）
        model.setCalibration(calibrationReport(outer.test, fit, calibration));

        // 8. 5 折分层交叉验证
        model.setCrossValidation(crossValidate(samples, CV_FOLDS, warnings));

        // 9. 多口径验证
        Map<String, Object> validation = new LinkedHashMap<>();
        validation.put("primarySplit", groupedPrimary ? "grouped-by-elder" : "stratified-random");
        validation.put("primarySplitNote", groupedPrimary
                ? "外层切分与交叉验证按老人分组，指标反映对新老人的泛化能力"
                : "老人数量不足，外层切分为随机分层，指标偏乐观");
        validation.put("stratified", summary("分层随机留出", outer.test, testScores));
        validation.put("group", groupValidation(samples, warnings));
        validation.put("temporal", temporalValidation(samples, warnings));
        model.setValidation(validation);

        model.setRoc(roc(testLabels, testScores));
        model.setImportance(importance(fit.weights));
        model.setWarnings(warnings);
        return model;
    }

    /**
     * 用训练折拟合参数：标准化均值/方差、权重、偏置与损失曲线。
     */
    private Fit fit(List<RiskSample> train) {
        Fit fit = new Fit();
        fit.means = means(train);
        fit.stds = stds(train, fit.means);
        int positives = (int) train.stream().filter(sample -> sample.label() == 1).count();
        int negatives = train.size() - positives;
        double posWeight = positives == 0 ? 1 : train.size() / (2.0 * positives);
        double negWeight = negatives == 0 ? 1 : train.size() / (2.0 * negatives);
        fit.bias = Math.log((positives + 1.0) / (negatives + 1.0));

        double[] weights = new double[RiskFeatures.size()];
        for (int epoch = 1; epoch <= EPOCHS; epoch++) {
            double[] gradient = new double[weights.length];
            double biasGradient = 0;
            double loss = 0;
            for (RiskSample sample : train) {
                double[] z = standardize(sample.features().toVector(), fit.means, fit.stds);
                double predicted = sigmoid(dot(weights, z) + fit.bias);
                double classWeight = sample.label() == 1 ? posWeight : negWeight;
                double error = (predicted - sample.label()) * classWeight;
                for (int i = 0; i < weights.length; i++) {
                    gradient[i] += error * z[i];
                }
                biasGradient += error;
                loss += classWeight * logLoss(sample.label(), predicted);
            }
            int size = train.size();
            for (int i = 0; i < weights.length; i++) {
                weights[i] -= LEARNING_RATE * (gradient[i] / size + L2 * weights[i]);
            }
            fit.bias -= LEARNING_RATE * biasGradient / size;
            if (contains(LOSS_EPOCHS, epoch)) {
                fit.lossCurve.add(new RiskModel.LossPoint(epoch, round(loss / size, 5)));
            }
        }
        fit.weights = weights;
        fit.psiEdges = psiEdges(train);
        return fit;
    }

    /**
     * 计算训练集各特征的分位数边界（10/30/50/70/90 分位），
     * 漂移监控据此做等频分桶，比正态近似更贴近真实分布。
     */
    private double[][] psiEdges(List<RiskSample> samples) {
        double[][] edges = new double[RiskFeatures.size()][5];
        double[] ratios = {0.1, 0.3, 0.5, 0.7, 0.9};
        for (int feature = 0; feature < RiskFeatures.size(); feature++) {
            List<Double> values = new ArrayList<>(samples.size());
            for (RiskSample sample : samples) {
                values.add(sample.features().toVector()[feature]);
            }
            Collections.sort(values);
            for (int index = 0; index < ratios.length; index++) {
                edges[feature][index] = percentile(values, ratios[index]);
            }
        }
        return edges;
    }

    /**
     * Platt scaling：在未参与拟合的校准集上学习 a/b，使 sigmoid(a·z+b) 成为校准概率。
     */
    private double[] fitPlatt(List<RiskSample> samples, Fit fit) {
        if (samples == null || samples.size() < 5
                || samples.stream().noneMatch(sample -> sample.label() == 1)
                || samples.stream().noneMatch(sample -> sample.label() == 0)) {
            return new double[]{1.0, 0.0};
        }
        double a = 1;
        double b = 0;
        double learningRate = 0.08;
        for (int epoch = 0; epoch < 400; epoch++) {
            double gradientA = 0;
            double gradientB = 0;
            for (RiskSample sample : samples) {
                double z = fit.z(sample.features());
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

    /**
     * 在校准集上按 F1 选择阈值，避免在测试集上调参导致的乐观偏差。
     */
    private double selectThreshold(List<RiskSample> samples, Fit fit, double[] calibration, double fallback) {
        if (samples == null || samples.isEmpty()) {
            return fallback;
        }
        List<Double> scores = new ArrayList<>();
        List<Integer> labels = new ArrayList<>();
        for (RiskSample sample : samples) {
            scores.add(sigmoid(calibration[0] * fit.z(sample.features()) + calibration[1]));
            labels.add(sample.label());
        }
        double bestThreshold = fallback;
        double bestF1 = -1;
        double bestRecall = -1;
        for (int step = 5; step <= 95; step++) {
            double threshold = step / 100.0;
            RiskModel.Metrics metrics = metrics(labels, scores, threshold);
            boolean better = metrics.getF1() > bestF1 + 1e-9
                    || (Math.abs(metrics.getF1() - bestF1) < 1e-9 && metrics.getRecall() > bestRecall);
            if (better) {
                bestF1 = metrics.getF1();
                bestRecall = metrics.getRecall();
                bestThreshold = threshold;
            }
        }
        return bestThreshold;
    }

    /**
     * 5 折分层交叉验证：每折都重新拟合（不校准），在验证折上以 0.5 为阈值评估。
     */
    private RiskModel.CrossValidation crossValidate(List<RiskSample> samples, int folds, List<String> warnings) {
        int positives = (int) samples.stream().filter(sample -> sample.label() == 1).count();
        int negatives = samples.size() - positives;
        int usableFolds = Math.min(folds, Math.min(positives, negatives));
        if (usableFolds < 2) {
            warnings.add("正负样本不足以做 5 折交叉验证，已跳过该步骤。");
            return null;
        }
        List<RiskSample> positivesList = new ArrayList<>();
        List<RiskSample> negativesList = new ArrayList<>();
        for (RiskSample sample : samples) {
            (sample.label() == 1 ? positivesList : negativesList).add(sample);
        }
        Random random = new Random(SEED + 7);
        Collections.shuffle(positivesList, random);
        Collections.shuffle(negativesList, random);

        // 折的构造方式决定指标含义：按老人分组 = 对新老人的泛化；随机分层 = 对同一批老人的内插
        Map<Long, List<RiskSample>> byElder = groupByElder(samples);
        boolean grouped = false;
        List<List<RiskSample>> foldBuckets = null;
        if (byElder.size() >= MIN_GROUPS && byElder.size() >= usableFolds) {
            foldBuckets = groupFolds(byElder, usableFolds);
            grouped = foldBuckets != null;
        }
        if (foldBuckets != null) {
            warnings.add("交叉验证按老人分组（" + byElder.size() + " 位），每折测试的老人未参与该折训练。");
        } else {
            List<List<RiskSample>> positiveFolds = partition(positivesList, usableFolds);
            List<List<RiskSample>> negativeFolds = partition(negativesList, usableFolds);
            foldBuckets = new ArrayList<>();
            for (int i = 0; i < usableFolds; i++) {
                List<RiskSample> fold = new ArrayList<>(positiveFolds.get(i));
                fold.addAll(negativeFolds.get(i));
                foldBuckets.add(fold);
            }
            warnings.add("交叉验证为随机分层折（老人仅 " + byElder.size() + " 位，无法按人分组），"
                    + "指标偏乐观，仅用于观察稳定性。");
        }

        RiskModel.CrossValidation cv = new RiskModel.CrossValidation();
        cv.setFolds(usableFolds);
        cv.setGrouped(grouped);
        cv.setGroups(byElder.size());
        cv.setSplitNote(grouped
                ? "按老人分组：" + byElder.size() + " 位老人分入 " + usableFolds + " 折，每折的老人不参与该折训练，指标代表对新老人的泛化能力。"
                : "随机分层折：老人数不足 " + MIN_GROUPS + " 位或无法均衡分组，同一老人可能跨训练/测试集，指标偏乐观。");
        List<Double> aucs = new ArrayList<>();
        List<Double> recalls = new ArrayList<>();
        List<Double> f1s = new ArrayList<>();
        for (int fold = 0; fold < usableFolds; fold++) {
            List<RiskSample> train = new ArrayList<>();
            List<RiskSample> test = new ArrayList<>(foldBuckets.get(fold));
            for (int i = 0; i < usableFolds; i++) {
                if (i != fold) {
                    train.addAll(foldBuckets.get(i));
                }
            }
            if (train.isEmpty() || test.isEmpty()) {
                continue;
            }
            Fit foldFit = fit(train);
            List<Double> scores = new ArrayList<>();
            List<Integer> labels = new ArrayList<>();
            for (RiskSample sample : test) {
                scores.add(sigmoid(foldFit.z(sample.features())));
                labels.add(sample.label());
            }
            RiskModel.Metrics metrics = metrics(labels, scores, 0.5);
            RiskModel.FoldResult detail = new RiskModel.FoldResult();
            detail.setFold(fold + 1);
            detail.setTrainSize(train.size());
            detail.setTestSize(test.size());
            detail.setPositives((int) labels.stream().filter(label -> label == 1).count());
            detail.setAuc(metrics.getAuc());
            detail.setRecall(metrics.getRecall());
            detail.setF1(metrics.getF1());
            cv.getDetails().add(detail);
            aucs.add(metrics.getAuc());
            recalls.add(metrics.getRecall());
            f1s.add(metrics.getF1());
        }
        if (aucs.isEmpty()) {
            return null;
        }
        cv.setMeanAuc(round(mean(aucs), 4));
        cv.setStdAuc(round(std(aucs), 4));
        cv.setMinAuc(round(Collections.min(aucs), 4));
        cv.setMaxAuc(round(Collections.max(aucs), 4));
        cv.setMeanRecall(round(mean(recalls), 4));
        cv.setMeanF1(round(mean(f1s), 4));
        return cv;
    }

    /**
     * 按老人分组留出：同一老人的记录不会同时出现在训练集与测试集，
     * 用于验证模型对"没见过的新老人"是否仍然有效。
     */
    private Map<String, Object> groupValidation(List<RiskSample> samples, List<String> warnings) {
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, List<RiskSample>> byElder = new LinkedHashMap<>();
        for (RiskSample sample : samples) {
            String key = sample.elderId() == null ? "unknown" : String.valueOf(sample.elderId());
            byElder.computeIfAbsent(key, k -> new ArrayList<>()).add(sample);
        }
        if (byElder.size() < 4) {
            warnings.add("参与训练的老人不足 4 位，按老人分组验证已跳过。");
            result.put("available", false);
            result.put("note", "老人数量不足，无法按人分组留出");
            return result;
        }
        List<String> keys = new ArrayList<>(byElder.keySet());
        Collections.shuffle(keys, new Random(SEED + 11));
        int testGroups = Math.max(1, (int) Math.round(keys.size() * TEST_RATIO));
        testGroups = Math.min(testGroups, keys.size() - 1);
        Set<String> testKeys = new LinkedHashSet<>(keys.subList(0, testGroups));
        List<RiskSample> train = new ArrayList<>();
        List<RiskSample> test = new ArrayList<>();
        for (Map.Entry<String, List<RiskSample>> entry : byElder.entrySet()) {
            (testKeys.contains(entry.getKey()) ? test : train).addAll(entry.getValue());
        }
        return holdout("group", "按老人分组留出", train, test, testKeys.size(), warnings);
    }

    /**
     * 按时间外推：用较早的记录训练，用最近的记录测试，模拟上线后的真实预测场景。
     */
    private Map<String, Object> temporalValidation(List<RiskSample> samples, List<String> warnings) {
        List<RiskSample> ordered = new ArrayList<>(samples);
        ordered.sort(Comparator.comparing(RiskSample::time,
                Comparator.nullsFirst(Comparator.naturalOrder())));
        int testSize = Math.max(1, (int) Math.round(ordered.size() * TEST_RATIO));
        List<RiskSample> train = ordered.subList(0, ordered.size() - testSize);
        List<RiskSample> test = ordered.subList(ordered.size() - testSize, ordered.size());
        Map<String, Object> result = holdout("temporal", "按时间外推", train, test, 0, warnings);
        result.put("note", "用早期记录训练、最近 20% 记录测试，更接近上线后的真实表现");
        return result;
    }

    private Map<String, Object> holdout(String key, String label, List<RiskSample> train,
                                        List<RiskSample> test, int groups, List<String> warnings) {
        if (train.isEmpty() || test.isEmpty()
                || train.stream().noneMatch(sample -> sample.label() == 1)
                || train.stream().noneMatch(sample -> sample.label() == 0)
                || test.stream().noneMatch(sample -> sample.label() == 1)
                || test.stream().noneMatch(sample -> sample.label() == 0)) {
            warnings.add(label + "的某一侧类别不完整，该口径指标仅供参考。");
        }
        Fit holdoutFit = fit(train);
        RiskModel temp = new RiskModel();
        temp.setMeans(holdoutFit.means);
        temp.setStds(holdoutFit.stds);
        temp.setWeights(holdoutFit.weights);
        temp.setBias(holdoutFit.bias);
        temp.setCalibrationA(1.0);
        temp.setCalibrationB(0.0);
        List<Double> scores = new ArrayList<>();
        List<Integer> labels = new ArrayList<>();
        for (RiskSample sample : test) {
            scores.add(temp.predict(sample.features()));
            labels.add(sample.label());
        }
        Map<String, Object> summary = summary(label, test, scores);
        summary.put("key", key);
        summary.put("trainSize", train.size());
        if (groups > 0) {
            summary.put("testGroups", groups);
        }
        return summary;
    }

    /** 把测试集打分结果整理为统一的多口径验证摘要 */
    private Map<String, Object> summary(String label, List<RiskSample> test, List<Double> scores) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("available", !test.isEmpty());
        summary.put("label", label);
        summary.put("testSize", test.size());
        summary.put("testPositives", (int) test.stream().filter(sample -> sample.label() == 1).count());
        List<Integer> labels = test.stream().map(RiskSample::label).toList();
        RiskModel.Metrics metrics = metrics(labels, scores, 0.5);
        summary.put("auc", metrics.getAuc());
        summary.put("recall", metrics.getRecall());
        summary.put("f1", metrics.getF1());
        return summary;
    }

    /** Bootstrap 重采样，返回 AUC 的 2.5% 与 97.5% 分位数 */
    private double[] bootstrapAuc(List<Integer> labels, List<Double> scores) {
        if (labels.size() < 8
                || labels.stream().noneMatch(label -> label == 1)
                || labels.stream().noneMatch(label -> label == 0)) {
            return new double[]{Double.NaN, Double.NaN};
        }
        Random random = new Random(SEED + 13);
        List<Double> aucs = new ArrayList<>();
        int size = labels.size();
        for (int iteration = 0; iteration < BOOTSTRAP_ITERATIONS; iteration++) {
            List<Integer> sampleLabels = new ArrayList<>(size);
            List<Double> sampleScores = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                int index = random.nextInt(size);
                sampleLabels.add(labels.get(index));
                sampleScores.add(scores.get(index));
            }
            if (sampleLabels.stream().noneMatch(label -> label == 1)
                    || sampleLabels.stream().noneMatch(label -> label == 0)) {
                continue;
            }
            aucs.add(auc(sampleLabels, sampleScores));
        }
        if (aucs.isEmpty()) {
            return new double[]{Double.NaN, Double.NaN};
        }
        Collections.sort(aucs);
        return new double[]{percentile(aucs, 0.025), percentile(aucs, 0.975)};
    }

    /** 校准报告：比较校准前后的 Brier 与 ECE，并输出校准曲线 */
    private RiskModel.Calibration calibrationReport(List<RiskSample> samples, Fit fit, double[] calibration) {
        RiskModel.Calibration report = new RiskModel.Calibration();
        report.setCalibrationSize(samples.size());
        if (samples.isEmpty()) {
            return report;
        }
        List<Double> before = new ArrayList<>();
        List<Double> after = new ArrayList<>();
        List<Integer> labels = new ArrayList<>();
        for (RiskSample sample : samples) {
            double z = fit.z(sample.features());
            before.add(sigmoid(z));
            after.add(sigmoid(calibration[0] * z + calibration[1]));
            labels.add(sample.label());
        }
        report.setBrierBefore(round(brier(before, labels), 4));
        report.setBrierAfter(round(brier(after, labels), 4));
        report.setEceBefore(round(ece(before, labels), 4));
        report.setEceAfter(round(ece(after, labels), 4));
        report.setCurve(curve(after, labels));
        return report;
    }

    /** 10 桶校准曲线：每桶的预测均值与实际漏服率 */
    private List<RiskModel.CalibrationPoint> curve(List<Double> probabilities, List<Integer> labels) {
        int bins = 5;
        String[] ranges = {"0.0-0.2", "0.2-0.4", "0.4-0.6", "0.6-0.8", "0.8-1.0"};
        int[] counts = new int[bins];
        int[] positives = new int[bins];
        double[] predictedSum = new double[bins];
        for (int i = 0; i < probabilities.size(); i++) {
            int bucket = Math.min(bins - 1, Math.max(0, (int) Math.floor(probabilities.get(i) * bins)));
            counts[bucket]++;
            predictedSum[bucket] += probabilities.get(i);
            positives[bucket] += labels.get(i);
        }
        List<RiskModel.CalibrationPoint> points = new ArrayList<>();
        for (int i = 0; i < bins; i++) {
            RiskModel.CalibrationPoint point = new RiskModel.CalibrationPoint();
            point.setRange(ranges[i]);
            point.setCount(counts[i]);
            point.setPredictedMean(counts[i] == 0 ? null : round(predictedSum[i] / counts[i], 4));
            point.setActualRate(counts[i] == 0 ? null : round(positives[i] * 1.0 / counts[i], 4));
            points.add(point);
        }
        return points;
    }

    private RiskModel.Metrics metrics(List<Integer> labels, List<Double> scores, double threshold) {
        int tp = 0;
        int fp = 0;
        int tn = 0;
        int fn = 0;
        for (int i = 0; i < labels.size(); i++) {
            boolean positive = labels.get(i) == 1;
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
        double accuracy = labels.isEmpty() ? 0 : (tp + tn) * 1.0 / labels.size();

        RiskModel.Metrics metrics = new RiskModel.Metrics();
        metrics.setAuc(auc(labels, scores));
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

    /** AUC（Mann-Whitney 秩和法，自动处理并列分数） */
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
        List<Integer> index = new ArrayList<>();
        for (int i = 0; i < scores.size(); i++) {
            index.add(i);
        }
        index.sort(Comparator.comparingDouble(scores::get));
        double[] ranks = new double[scores.size()];
        int i = 0;
        while (i < index.size()) {
            int j = i;
            while (j + 1 < index.size()
                    && Double.compare(scores.get(index.get(j + 1)), scores.get(index.get(i))) == 0) {
                j++;
            }
            double averageRank = (i + j + 2) / 2.0;
            for (int k = i; k <= j; k++) {
                ranks[index.get(k)] = averageRank;
            }
            i = j + 1;
        }
        double positiveRankSum = 0;
        for (int k = 0; k < ranks.length; k++) {
            if (labels.get(k) == 1) {
                positiveRankSum += ranks[k];
            }
        }
        return round((positiveRankSum - positives * (positives + 1) / 2.0) / (positives * (double) negatives), 4);
    }

    private double brier(List<Double> probabilities, List<Integer> labels) {
        double sum = 0;
        for (int i = 0; i < probabilities.size(); i++) {
            double diff = probabilities.get(i) - labels.get(i);
            sum += diff * diff;
        }
        return probabilities.isEmpty() ? 0 : sum / probabilities.size();
    }

    /** 期望校准误差：各概率桶 |预测均值 − 实际发生率| 的样本加权平均 */
    private double ece(List<Double> probabilities, List<Integer> labels) {
        if (probabilities.isEmpty()) {
            return 0;
        }
        int bins = 10;
        int[] counts = new int[bins];
        int[] positives = new int[bins];
        double[] predictedSum = new double[bins];
        for (int i = 0; i < probabilities.size(); i++) {
            int bucket = Math.min(bins - 1, Math.max(0, (int) Math.floor(probabilities.get(i) * bins)));
            counts[bucket]++;
            predictedSum[bucket] += probabilities.get(i);
            positives[bucket] += labels.get(i);
        }
        double total = 0;
        for (int i = 0; i < bins; i++) {
            if (counts[i] == 0) {
                continue;
            }
            total += Math.abs(predictedSum[i] / counts[i] - positives[i] * 1.0 / counts[i]) * counts[i];
        }
        return total / probabilities.size();
    }

    private List<RiskModel.RocPoint> roc(List<Integer> labels, List<Double> scores) {
        List<RiskModel.RocPoint> points = new ArrayList<>();
        long positives = labels.stream().filter(label -> label == 1).count();
        long negatives = labels.size() - positives;
        for (int step = 1; step <= 19; step++) {
            double threshold = step / 20.0;
            int tp = 0;
            int fp = 0;
            for (int i = 0; i < labels.size(); i++) {
                if (scores.get(i) < threshold) {
                    continue;
                }
                if (labels.get(i) == 1) {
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

    /**
     * 按老人分组切分：同一位老人的全部样本只会落在训练或测试一侧。
     * <p>
     * 为什么必须这样做：漏服会成串出现在同一位老人身上，随机切分等于让模型在测试集里
     * "见过这个人"，AUC 会明显偏高。分组切分评估的是"对没见过的老人"是否仍然有效。
     *
     * @return 任一侧类别不全或无法分组时返回 null，由调用方退化到随机分层切分
     */
    private Split groupedSplit(List<RiskSample> samples, double ratio, Random random) {
        Map<Long, List<RiskSample>> byElder = groupByElder(samples);
        if (byElder.size() < MIN_GROUPS) {
            return null;
        }
        List<Long> keys = new ArrayList<>(byElder.keySet());
        Collections.shuffle(keys, random);
        int target = Math.max(1, (int) Math.round(samples.size() * ratio));
        Split split = new Split();
        int testCount = 0;
        for (Long key : keys) {
            List<RiskSample> group = byElder.get(key);
            if (testCount < target || split.test.isEmpty()) {
                split.test.addAll(group);
                testCount += group.size();
            } else {
                split.train.addAll(group);
            }
        }
        if (split.train.isEmpty() || split.test.isEmpty()) {
            return null;
        }
        // 两组都必须同时含正负样本，否则 AUC 无意义
        if (!bothClasses(split.train) || !bothClasses(split.test)) {
            return null;
        }
        Collections.shuffle(split.train, random);
        Collections.shuffle(split.test, random);
        return split;
    }

    /**
     * 按老人分组构造交叉验证折：同一位老人的全部样本只会出现在同一折里。
     * <p>
     * 分配用「大组优先、进最少的那一折」的贪心策略，使各折样本量接近；随后要求每折同时含正负样本，
     * 否则该折 AUC 无法计算。单次分配失败时做有限次随机重启，仍失败则返回 null，
     * 由调用方退化为随机分层折并明确标注「指标偏乐观」。
     *
     * @return 成功时返回恰好 folds 个非空且类别齐全的折；无法满足时返回 null
     */
    private List<List<RiskSample>> groupFolds(Map<Long, List<RiskSample>> byElder, int folds) {
        final int attempts = 30;
        for (int attempt = 0; attempt < attempts; attempt++) {
            List<Long> keys = new ArrayList<>(byElder.keySet());
            Collections.shuffle(keys, new Random(SEED + 31L * attempt));
            // 大组优先，减小"最后一组塞不下"造成的折间失衡
            keys.sort((left, right) -> Integer.compare(byElder.get(right).size(), byElder.get(left).size()));
            List<List<RiskSample>> buckets = new ArrayList<>();
            for (int i = 0; i < folds; i++) {
                buckets.add(new ArrayList<>());
            }
            for (Long key : keys) {
                int target = 0;
                for (int i = 1; i < folds; i++) {
                    if (buckets.get(i).size() < buckets.get(target).size()) {
                        target = i;
                    }
                }
                buckets.get(target).addAll(byElder.get(key));
            }
            boolean usable = true;
            for (List<RiskSample> bucket : buckets) {
                if (bucket.isEmpty() || !bothClasses(bucket)) {
                    usable = false;
                    break;
                }
            }
            if (usable) {
                return buckets;
            }
        }
        return null;
    }

    /** 按老人分组，保持插入顺序 */
    private Map<Long, List<RiskSample>> groupByElder(List<RiskSample> samples) {
        Map<Long, List<RiskSample>> byElder = new LinkedHashMap<>();
        for (RiskSample sample : samples) {
            Long key = sample.elderId() == null ? -1L : sample.elderId();
            byElder.computeIfAbsent(key, ignored -> new ArrayList<>()).add(sample);
        }
        return byElder;
    }

    /** 参与训练的不同老人数量 */
    private int distinctElders(List<RiskSample> samples) {
        Set<Long> elders = new LinkedHashSet<>();
        for (RiskSample sample : samples) {
            elders.add(sample.elderId() == null ? -1L : sample.elderId());
        }
        return elders.size();
    }

    private boolean bothClasses(List<RiskSample> samples) {
        boolean positive = false;
        boolean negative = false;
        for (RiskSample sample : samples) {
            if (sample.label() == 1) {
                positive = true;
            } else {
                negative = true;
            }
        }
        return positive && negative;
    }

    /**
     * 分层切分：正负样本各自按比例留出测试集，避免测试集类别失衡。
     * <p>
     * 注意：本方法不区分老人，同一老人可能同时出现在两侧，仅在所有老人都不足
     * {@link #MIN_GROUPS} 位时作为降级路径使用，其指标只能看稳定性、不能当作泛化能力。
     */
    private Split stratifiedSplit(List<RiskSample> samples, double ratio, Random random) {
        List<RiskSample> positives = new ArrayList<>();
        List<RiskSample> negatives = new ArrayList<>();
        for (RiskSample sample : samples) {
            (sample.label() == 1 ? positives : negatives).add(sample);
        }
        Collections.shuffle(positives, random);
        Collections.shuffle(negatives, random);

        int posTest = positives.size() >= 5 ? (int) Math.round(positives.size() * ratio) : 0;
        int negTest = negatives.size() >= 5 ? (int) Math.round(negatives.size() * ratio) : 0;
        posTest = Math.min(posTest, Math.max(0, positives.size() - 1));
        negTest = Math.min(negTest, Math.max(0, negatives.size() - 1));

        Split split = new Split();
        split.test.addAll(positives.subList(0, posTest));
        split.test.addAll(negatives.subList(0, negTest));
        split.train.addAll(positives.subList(posTest, positives.size()));
        split.train.addAll(negatives.subList(negTest, negatives.size()));
        Collections.shuffle(split.train, random);
        Collections.shuffle(split.test, random);
        return split;
    }

    private List<List<RiskSample>> partition(List<RiskSample> samples, int folds) {
        List<List<RiskSample>> parts = new ArrayList<>();
        for (int i = 0; i < folds; i++) {
            parts.add(new ArrayList<>());
        }
        for (int i = 0; i < samples.size(); i++) {
            parts.get(i % folds).add(samples.get(i));
        }
        return parts;
    }

    private double mean(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    private double std(List<Double> values) {
        if (values.size() < 2) {
            return 0;
        }
        double mean = mean(values);
        double variance = values.stream()
                .mapToDouble(value -> (value - mean) * (value - mean))
                .sum() / (values.size() - 1);
        return Math.sqrt(variance);
    }

    private double percentile(List<Double> sorted, double ratio) {
        if (sorted.isEmpty()) {
            return Double.NaN;
        }
        double position = ratio * (sorted.size() - 1);
        int lower = (int) Math.floor(position);
        int upper = (int) Math.ceil(position);
        if (lower == upper) {
            return sorted.get(lower);
        }
        double weight = position - lower;
        return sorted.get(lower) * (1 - weight) + sorted.get(upper) * weight;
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
            // 保留 0 方差原值：推理时按 1 保护，漂移监控据此跳过"无变异"特征
        }
        return stds;
    }

    private double[] standardize(double[] vector, double[] means, double[] stds) {
        double[] result = new double[vector.length];
        for (int i = 0; i < vector.length; i++) {
            double std = stds[i] < 1e-6 ? 1 : stds[i];
            result[i] = (vector[i] - means[i]) / std;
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

    private static class Fit {
        private double[] means;
        private double[] stds;
        private double[] weights;
        private double bias;
        private double[][] psiEdges;
        private final List<RiskModel.LossPoint> lossCurve = new ArrayList<>();

        private double z(RiskFeatures features) {
            double[] vector = features.toVector();
            double sum = bias;
            for (int i = 0; i < weights.length && i < vector.length; i++) {
                double std = stds[i] == 0 ? 1 : stds[i];
                sum += weights[i] * (vector[i] - means[i]) / std;
            }
            return sum;
        }
    }
}
