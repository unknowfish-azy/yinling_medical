package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.ml.LogisticRegressionTrainer;
import com.example.ylysh.ml.RiskFeatureExtractor;
import com.example.ylysh.ml.RiskFeatures;
import com.example.ylysh.ml.RiskModel;
import com.example.ylysh.ml.RiskSample;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 用药漏服风险模型的训练、持久化与在线推理。
 * <p>
 * 训练数据直接来自 voice_report 的真实历史记录，标签由最终状态推导；
 * 模型产物写入本地 JSON 文件，应用重启后自动加载。未训练或加载失败时，
 * 上层自动回退到 {@link RiskScoringService} 的规则评分，保证演示不中断。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RiskModelService {

    /** 单次训练最多读取的记录数，防止误操作拖垮演示环境 */
    private static final int MAX_TRAIN_RECORDS = 20000;
    /** 训练窗口（天） */
    private static final int TRAIN_WINDOW_DAYS = 90;
    /** 可训练的最小样本数 */
    private static final int MIN_SAMPLES = 12;

    private static final DateTimeFormatter VERSION_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final VoiceRecordService voiceRecordService;
    private final ObjectMapper objectMapper;
    private final RiskFeatureExtractor featureExtractor = new RiskFeatureExtractor();
    private final LogisticRegressionTrainer trainer = new LogisticRegressionTrainer();

    @Value("${risk.model.path:./model/risk-model.json}")
    private String modelPath;

    private volatile RiskModel model;
    private volatile String lastError;
    private volatile String lastTrainAt;

    /**
     * 启动时加载上次训练产物；文件不存在或损坏时保持未训练状态。
     */
    @PostConstruct
    public void load() {
        Path path = Paths.get(modelPath).toAbsolutePath();
        if (!Files.isRegularFile(path)) {
            log.info("未发现风险模型文件，当前使用规则评分：{}", path);
            return;
        }
        try {
            RiskModel loaded = objectMapper.readValue(path.toFile(), RiskModel.class);
            if (loaded.getWeights() != null && loaded.getWeights().length == RiskFeatures.size()) {
                model = loaded;
                lastTrainAt = loaded.getTrainedAt();
                log.info("风险模型加载成功，version={}，AUC={}，样本={}",
                        loaded.getVersion(),
                        loaded.getMetrics() == null ? "—" : loaded.getMetrics().getAuc(),
                        loaded.getDataset() == null ? "—" : loaded.getDataset().getTotal());
            } else {
                log.warn("风险模型文件特征维度不匹配，已忽略：{}", path);
            }
        } catch (Exception e) {
            lastError = "模型加载失败：" + e.getMessage();
            log.warn("风险模型加载失败，回退规则评分：{}", e.getMessage());
        }
    }

    /**
     * 使用数据库中的真实历史记录重新训练模型，并落盘。
     */
    public synchronized Map<String, Object> train() {
        LocalDateTime start = LocalDateTime.now();
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                    .ge(VoiceRecord::getCreatedAt, start.minusDays(TRAIN_WINDOW_DAYS))
                    .orderByAsc(VoiceRecord::getCreatedAt)
                    .last("LIMIT " + MAX_TRAIN_RECORDS));
            Map<Long, List<VoiceRecord>> grouped = featureExtractor.groupByElder(records);
            List<RiskSample> samples = featureExtractor.extractAll(grouped);

            if (samples.size() < MIN_SAMPLES) {
                lastError = "可训练样本仅 " + samples.size() + " 条，至少需要 " + MIN_SAMPLES
                        + " 条已确认/漏服记录，请先积累或导入演示数据";
                result.put("trained", false);
                result.put("message", lastError);
                result.put("sampleCount", samples.size());
                return result;
            }

            String version = "risk-lr-" + LocalDateTime.now().format(VERSION_FORMATTER);
            RiskModel trained = trainer.train(samples, version, LocalDateTime.now().format(TIME_FORMATTER));
            persist(trained);

            model = trained;
            lastError = null;
            lastTrainAt = trained.getTrainedAt();

            result.put("trained", true);
            result.put("model", trained);
            result.put("message", "训练完成：" + trained.getDataset().getTotal() + " 条样本，"
                    + "测试集 AUC " + trained.getMetrics().getAuc()
                    + "，召回率 " + trained.getBestMetrics().getRecall());
            log.info("风险模型训练完成，version={}，samples={}，AUC={}，耗时={}ms",
                    version, trained.getDataset().getTotal(), trained.getMetrics().getAuc(),
                    java.time.Duration.between(start, LocalDateTime.now()).toMillis());
        } catch (Exception e) {
            lastError = "训练失败：" + e.getMessage();
            result.put("trained", false);
            result.put("message", lastError);
            log.error("风险模型训练失败", e);
        }
        return result;
    }

    public Optional<RiskModel> current() {
        return Optional.ofNullable(model);
    }

    /**
     * 在线推理；模型不可用时返回 -1，由调用方回退规则预测。
     */
    public double predict(RiskFeatures features) {
        RiskModel current = model;
        if (current == null || features == null) {
            return -1;
        }
        double probability = current.predict(features);
        if (Double.isNaN(probability) || probability < 0) {
            return -1;
        }
        return Math.max(0.02, Math.min(0.98, probability));
    }

    /**
     * 模型卡：训练状态、评测指标、ROC、特征重要度与训练配置。
     */
    public Map<String, Object> card() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("trained", model != null);
        data.put("modelPath", Paths.get(modelPath).toAbsolutePath().toString());
        data.put("lastError", lastError);
        data.put("lastTrainAt", lastTrainAt);
        data.put("summary", summary());

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("windowDays", TRAIN_WINDOW_DAYS);
        config.put("epochs", LogisticRegressionTrainer.EPOCHS);
        config.put("learningRate", LogisticRegressionTrainer.LEARNING_RATE);
        config.put("l2", LogisticRegressionTrainer.L2);
        config.put("testRatio", LogisticRegressionTrainer.TEST_RATIO);
        config.put("seed", LogisticRegressionTrainer.SEED);
        config.put("minSamples", MIN_SAMPLES);
        data.put("config", config);

        if (model != null) {
            data.put("model", model);
            List<String> notes = new ArrayList<>();
            notes.add("标签来自历史记录：已确认服药=0，疑似/严重漏服=1，待确认与需关注不参与训练");
            notes.add("每条样本只使用该次服药之前的历史计算特征，避免未来信息泄漏");
            notes.add("测试集按正负样本分层留出 20%，AUC 使用 Mann-Whitney 排序法计算");
            notes.add("特征之间存在相关性，系数表示控制其他特征后的边际效应，不代表因果关系");
            notes.add("最优阈值按测试集 F1 选出，仅用于风险打标；线上风险分仍按 0~100 分展示");
            data.put("notes", notes);
        } else {
            data.put("hint", lastError == null
                    ? "尚未训练：点击「训练模型」会读取最近 90 天的真实用药记录完成一次离线训练"
                    : lastError);
        }
        return data;
    }

    public String summary() {
        RiskModel current = model;
        if (current == null) {
            return "MedGuard-RiskEngine v1（规则评分 · 未训练模型）";
        }
        double auc = current.getMetrics() == null ? 0 : current.getMetrics().getAuc();
        return "MedGuard-RiskEngine " + current.getVersion() + "（逻辑回归 · 测试集 AUC " + auc + "）";
    }

    private void persist(RiskModel trained) throws IOException {
        Path path = Paths.get(modelPath).toAbsolutePath();
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), trained);
        log.info("风险模型已写入：{}", path);
    }
}
