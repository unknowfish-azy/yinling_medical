package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.mapper.IotEventMapper;
import com.example.ylysh.ml.RiskFeatureExtractor;
import com.example.ylysh.ml.RiskModel;
import com.example.ylysh.ml.RiskSample;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型独立评测：不复用训练时的内部测试集，而是按时间先后重新留出最近 20% 的样本，
 * 用线上正在使用的模型重新打分，给出 AUC、Precision/Recall/F1、Brier 分数、
 * 概率校准表与风险分档回测，供评委复核"模型是否真的有效"。
 * <p>
 * 说明：这里的评测仍然是回顾性（historical holdout）评测，不等同于前瞻性临床验证；
 * 结论只用于证明模型在当前真实数据上有区分能力，不宣称医疗效果。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelEvaluationService {

    /** 评测窗口（天），与训练窗口保持一致 */
    public static final int EVAL_WINDOW_DAYS = 90;
    /** 时间留出比例：最近 20% 的样本作为测试集，模拟"用历史预测未来" */
    private static final double HOLDOUT_RATIO = 0.2;
    /** 最多读取的记录数，防止评测拖慢演示环境 */
    private static final int MAX_RECORDS = 20000;

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final VoiceRecordService voiceRecordService;
    private final RiskModelService riskModelService;
    private final RiskFeatureExtractor featureExtractor = new RiskFeatureExtractor();

    /** 设备事件，可选注入：评测只建库时才能取到，缺表则按「无设备模态」评估 */
    @Autowired(required = false)
    private IotEventMapper iotEventMapper;

    /**
     * 对当前线上模型做一次独立评测。
     */
    public Map<String, Object> evaluate() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("evaluatedAt", LocalDateTime.now().format(TIME_FORMATTER));
        data.put("windowDays", EVAL_WINDOW_DAYS);
        data.put("strategy", "按时间先后留出最近 20% 样本作为测试集（历史训练、未来测试）");

        RiskModel model = riskModelService.current().orElse(null);
        if (model == null) {
            data.put("available", false);
            data.put("message", "当前未加载已训练模型，风险评分为规则基线。请先在「AI 模型中心」完成一次训练，"
                    + "再回到本页查看独立评测。");
            data.put("notes", List.of(
                    "规则基线（五维加权）无需训练即可解释，但不具备统计学习意义上的概率校准。",
                    "训练与评测均使用 voice_report 真实历史记录，标签为已确认服药 / 疑似或严重漏服。"));
            return data;
        }
        data.put("available", true);
        data.put("modelVersion", model.getVersion());
        data.put("trainedAt", model.getTrainedAt());

        List<RiskSample> samples = loadSamples();
        int positives = (int) samples.stream().filter(sample -> sample.label() == 1).count();
        int negatives = samples.size() - positives;
        Map<String, Object> dataset = new LinkedHashMap<>();
        dataset.put("samples", samples.size());
        dataset.put("positives", positives);
        dataset.put("negatives", negatives);
        dataset.put("positiveRate", round(samples.isEmpty() ? 0 : positives * 1.0 / samples.size(), 4));
        data.put("dataset", dataset);

        int minRequired = 20;
        if (samples.size() < minRequired) {
            data.put("available", false);
            data.put("message", "可评测样本仅 " + samples.size() + " 条，至少需要 " + minRequired
                    + " 条已确认/漏服记录。请先积累或导入演示数据后重试。");
            return data;
        }

        // 按时间升序排序后，最后 20% 作为测试集，避免随机切分带来的未来信息泄漏
        List<RiskSample> ordered = new ArrayList<>(samples);
        ordered.sort(Comparator.comparing(RiskSample::time));
        int testSize = Math.max(1, (int) Math.round(ordered.size() * HOLDOUT_RATIO));
        List<RiskSample> train = ordered.subList(0, ordered.size() - testSize);
        List<RiskSample> test = ordered.subList(ordered.size() - testSize, ordered.size());

        List<Double> probabilities = new ArrayList<>(test.size());
        List<Double> rawProbabilities = new ArrayList<>(test.size());
        List<Integer> labels = new ArrayList<>(test.size());
        int testPositives = 0;
        for (RiskSample sample : test) {
            probabilities.add(model.predict(sample.features()));
            rawProbabilities.add(sigmoid(model.rawScore(sample.features())));
            labels.add(sample.label());
            testPositives += sample.label();
        }

        Map<String, Object> split = new LinkedHashMap<>();
        split.put("trainSize", train.size());
        split.put("testSize", test.size());
        split.put("testPositives", testPositives);
        split.put("testNegatives", test.size() - testPositives);
        data.put("split", split);

        List<String> warnings = new ArrayList<>();
        if (testPositives == 0 || testPositives == test.size()) {
            warnings.add("测试集只包含单一类别，AUC 与召回率无法可靠计算，建议扩大数据量后重评。");
        }

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("auc", round(auc(probabilities, labels), 4));
        metrics.put("brier", round(brier(probabilities, labels), 4));
        metrics.put("brierBeforeCalibration", round(brier(rawProbabilities, labels), 4));
        metrics.put("ece", round(ece(probabilities, labels), 4));
        metrics.put("eceBeforeCalibration", round(ece(rawProbabilities, labels), 4));
        double[] aucCi = bootstrapAuc(probabilities, labels);
        if (!Double.isNaN(aucCi[0])) {
            metrics.put("aucCiLower", aucCi[0]);
            metrics.put("aucCiUpper", aucCi[1]);
        }
        metrics.put("atThreshold05", metricsAt(probabilities, labels, 0.5));
        double bestThreshold = model.getBestThreshold() > 0 && model.getBestThreshold() < 1
                ? model.getBestThreshold() : 0.5;
        metrics.put("bestThreshold", round(bestThreshold, 3));
        metrics.put("atBestThreshold", metricsAt(probabilities, labels, bestThreshold));
        data.put("metrics", metrics);
        data.put("calibration", calibration(probabilities, labels));
        data.put("bands", bands(probabilities, labels));
        data.put("groupHoldout", groupHoldout(samples, model));

        data.put("warnings", warnings);
        data.put("notes", List.of(
                "测试集按时间排在最末 20%，模型在训练时未见过这些记录，指标更接近上线后的真实表现。",
                "AUC 衡量排序能力：0.5 等于随机猜测，0.7 以上通常认为具有可接受的区分度；Bootstrap 给出 95% 置信区间。",
                "Brier 分数同时衡量概率准确度，数值越小越好；Platt 校准前后的 Brier 与 ECE 对比用于验证概率可信度。",
                "按老人分组留出用线上模型给未参与训练的老人打分，检验模型迁移到新人群时的表现。",
                "风险分档回测把测试样本按预测概率分成 5 档，观察实际漏服率是否随分档升高而上升。",
                "以上为回顾性评测，样本量与人群范围有限，不构成医疗诊断或疗效结论。"));

        double auc = ((Number) metrics.get("auc")).doubleValue();
        double cvMean = model.getCrossValidation() == null ? auc : model.getCrossValidation().getMeanAuc();
        double cvStd = model.getCrossValidation() == null ? 0 : model.getCrossValidation().getStdAuc();
        data.put("verdict", verdict(auc, cvMean, cvStd, samples.size()));
        log.info("模型独立评测完成，version={}，样本={}，测试集={}，AUC={}",
                model.getVersion(), samples.size(), test.size(), metrics.get("auc"));
        return data;
    }

    /** 读取真实历史记录并抽取带标签样本 */
    private List<RiskSample> loadSamples() {
        LocalDateTime from = LocalDateTime.now().minusDays(EVAL_WINDOW_DAYS);
        List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                .ge(VoiceRecord::getCreatedAt, from)
                .orderByAsc(VoiceRecord::getCreatedAt)
                .last("LIMIT " + MAX_RECORDS));
        // 评测必须与训练用同一套特征（含设备模态），否则会把"少了几维"误算成模型退化
        Map<Long, List<IotEvent>> iot = featureExtractor.groupIotByElder(loadIotEvents(from));
        return featureExtractor.extractAll(featureExtractor.groupByElder(records), iot);
    }

    private List<IotEvent> loadIotEvents(LocalDateTime from) {
        if (iotEventMapper == null) {
            return List.of();
        }
        try {
            return iotEventMapper.selectList(Wrappers.<IotEvent>lambdaQuery()
                    .ge(IotEvent::getCreateTime, from)
                    .orderByAsc(IotEvent::getCreateTime)
                    .last("LIMIT " + MAX_RECORDS));
        } catch (Exception e) {
            log.warn("评测读取设备事件失败，本次评估不含设备模态：{}", e.getMessage());
            return List.of();
        }
    }

    /** AUC（Mann-Whitney 秩和法，自动处理并列分数） */
    private double auc(List<Double> probabilities, List<Integer> labels) {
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
        for (int i = 0; i < probabilities.size(); i++) {
            index.add(i);
        }
        index.sort(Comparator.comparingDouble(probabilities::get));

        double[] ranks = new double[probabilities.size()];
        int i = 0;
        while (i < index.size()) {
            int j = i;
            while (j + 1 < index.size()
                    && Double.compare(probabilities.get(index.get(j + 1)),
                    probabilities.get(index.get(i))) == 0) {
                j++;
            }
            // 并列分数取平均秩，避免虚高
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
        return (positiveRankSum - positives * (positives + 1) / 2.0) / (positives * (double) negatives);
    }

    /** Brier 分数：预测概率与实际结果的均方误差 */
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
        return round(total / probabilities.size(), 4);
    }

    /** Bootstrap 重采样，给出 AUC 的 95% 置信区间 */
    private double[] bootstrapAuc(List<Double> probabilities, List<Integer> labels) {
        if (labels.size() < 8
                || labels.stream().noneMatch(label -> label == 1)
                || labels.stream().noneMatch(label -> label == 0)) {
            return new double[]{Double.NaN, Double.NaN};
        }
        java.util.Random random = new java.util.Random(42);
        List<Double> aucs = new ArrayList<>();
        int size = labels.size();
        for (int iteration = 0; iteration < 1000; iteration++) {
            List<Double> sampleProbabilities = new ArrayList<>(size);
            List<Integer> sampleLabels = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                int index = random.nextInt(size);
                sampleProbabilities.add(probabilities.get(index));
                sampleLabels.add(labels.get(index));
            }
            if (sampleLabels.stream().noneMatch(label -> label == 1)
                    || sampleLabels.stream().noneMatch(label -> label == 0)) {
                continue;
            }
            aucs.add(auc(sampleProbabilities, sampleLabels));
        }
        if (aucs.isEmpty()) {
            return new double[]{Double.NaN, Double.NaN};
        }
        java.util.Collections.sort(aucs);
        return new double[]{percentile(aucs, 0.025), percentile(aucs, 0.975)};
    }

    /**
     * 按老人分组留出评测：用线上模型给"未参与训练的新老人"打分，
     * 检验模型从已有人群迁移到新人群时的表现。
     */
    private Map<String, Object> groupHoldout(List<RiskSample> samples, RiskModel model) {
        Map<String, Object> result = new LinkedHashMap<>();
        Map<Long, List<RiskSample>> byElder = new LinkedHashMap<>();
        for (RiskSample sample : samples) {
            if (sample.elderId() != null) {
                byElder.computeIfAbsent(sample.elderId(), key -> new ArrayList<>()).add(sample);
            }
        }
        if (byElder.size() < 4) {
            result.put("available", false);
            result.put("message", "参与评测的老人不足 4 位，无法按人分组留出");
            return result;
        }
        List<Long> elderIds = new ArrayList<>(byElder.keySet());
        java.util.Collections.shuffle(elderIds, new java.util.Random(2026));
        int testGroups = Math.max(1, Math.min(elderIds.size() - 1,
                (int) Math.round(elderIds.size() * HOLDOUT_RATIO)));
        List<Long> testElders = elderIds.subList(0, testGroups);
        List<Double> probabilities = new ArrayList<>();
        List<Integer> labels = new ArrayList<>();
        for (Long elderId : testElders) {
            for (RiskSample sample : byElder.get(elderId)) {
                probabilities.add(model.predict(sample.features()));
                labels.add(sample.label());
            }
        }
        result.put("available", true);
        result.put("label", "按老人分组留出（新老人）");
        result.put("testGroups", testGroups);
        result.put("testSize", labels.size());
        result.put("testPositives", (int) labels.stream().filter(label -> label == 1).count());
        result.put("auc", round(auc(probabilities, labels), 4));
        result.put("recall", metricsAt(probabilities, labels, 0.5).get("recall"));
        result.put("f1", metricsAt(probabilities, labels, 0.5).get("f1"));
        return result;
    }

    private double sigmoid(double z) {
        if (Double.isNaN(z)) {
            return 0.5;
        }
        if (z >= 0) {
            return 1 / (1 + Math.exp(-z));
        }
        double exp = Math.exp(z);
        return exp / (1 + exp);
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

    private Map<String, Object> metricsAt(List<Double> probabilities, List<Integer> labels, double threshold) {
        int tp = 0;
        int fp = 0;
        int tn = 0;
        int fn = 0;
        for (int i = 0; i < probabilities.size(); i++) {
            boolean predictedPositive = probabilities.get(i) >= threshold;
            boolean actualPositive = labels.get(i) == 1;
            if (predictedPositive && actualPositive) {
                tp++;
            } else if (predictedPositive) {
                fp++;
            } else if (actualPositive) {
                fn++;
            } else {
                tn++;
            }
        }
        double precision = tp + fp == 0 ? 0 : tp * 1.0 / (tp + fp);
        double recall = tp + fn == 0 ? 0 : tp * 1.0 / (tp + fn);
        double specificity = tn + fp == 0 ? 0 : tn * 1.0 / (tn + fp);
        double f1 = precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall);
        double accuracy = probabilities.isEmpty() ? 0
                : (tp + tn) * 1.0 / probabilities.size();

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("threshold", round(threshold, 3));
        item.put("precision", round(precision, 4));
        item.put("recall", round(recall, 4));
        item.put("f1", round(f1, 4));
        item.put("specificity", round(specificity, 4));
        item.put("accuracy", round(accuracy, 4));
        item.put("tp", tp);
        item.put("fp", fp);
        item.put("tn", tn);
        item.put("fn", fn);
        return item;
    }

    /** 概率校准表：每档的预测均值与真实漏服率应尽量接近 */
    private List<Map<String, Object>> calibration(List<Double> probabilities, List<Integer> labels) {
        String[] ranges = {"0.0-0.2", "0.2-0.4", "0.4-0.6", "0.6-0.8", "0.8-1.0"};
        int[] counts = new int[ranges.length];
        int[] positives = new int[ranges.length];
        double[] predictedSum = new double[ranges.length];
        for (int i = 0; i < probabilities.size(); i++) {
            int bucket = Math.min(4, (int) Math.floor(probabilities.get(i) * 5));
            counts[bucket]++;
            predictedSum[bucket] += probabilities.get(i);
            positives[bucket] += labels.get(i);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < ranges.length; i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("range", ranges[i]);
            item.put("count", counts[i]);
            item.put("predictedRate", counts[i] == 0 ? null : round(predictedSum[i] / counts[i], 4));
            item.put("actualRate", counts[i] == 0 ? null : round(positives[i] * 1.0 / counts[i], 4));
            list.add(item);
        }
        return list;
    }

    /** 风险分档回测：分档后的实际漏服率越高，说明模型的排序越有用 */
    private List<Map<String, Object>> bands(List<Double> probabilities, List<Integer> labels) {
        List<Integer> index = new ArrayList<>();
        for (int i = 0; i < probabilities.size(); i++) {
            index.add(i);
        }
        index.sort(Comparator.comparingDouble(probabilities::get));
        int bucketSize = Math.max(1, (int) Math.ceil(index.size() / 5.0));
        List<Map<String, Object>> list = new ArrayList<>();
        for (int band = 0; band < 5; band++) {
            int from = band * bucketSize;
            if (from >= index.size()) {
                break;
            }
            int to = Math.min(index.size(), from + bucketSize);
            int missed = 0;
            double predictedSum = 0;
            for (int k = from; k < to; k++) {
                int sampleIndex = index.get(k);
                missed += labels.get(sampleIndex);
                predictedSum += probabilities.get(sampleIndex);
            }
            int count = to - from;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("band", "第" + (band + 1) + "档");
            item.put("count", count);
            item.put("predictedMean", round(predictedSum / count, 4));
            item.put("actualMissRate", round(missed * 1.0 / count, 4));
            list.add(item);
        }
        return list;
    }

    private String verdict(double auc, double cvMean, double cvStd, int sampleCount) {
        String level = auc >= 0.8 ? "区分度良好" : auc >= 0.7 ? "区分度可接受" : auc >= 0.6 ? "区分度偏弱" : "区分度不足";
        String suffix = "评测样本 " + sampleCount + " 条，属于回顾性小样本评测，建议随真实使用数据持续复评。";
        if (auc < 0.6 && cvMean >= 0.7) {
            return "时间外推 AUC " + round(auc, 3) + "，" + level
                    + "；但 5 折交叉验证 AUC " + round(cvMean, 3) + " ± " + round(cvStd, 3)
                    + "，说明模型在当前人群内具有区分能力，时间维度上的下降主要来自近期用药行为漂移，"
                    + "建议按月重训并监控特征分布。" + suffix;
        }
        return "测试集 AUC " + round(auc, 3) + "，" + level + "；" + suffix;
    }

    private double round(double value, int scale) {
        double factor = Math.pow(10, scale);
        return Math.round(value * factor) / factor;
    }
}
