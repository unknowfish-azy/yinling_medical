package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.ModelVersion;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.mapper.IotEventMapper;
import com.example.ylysh.mapper.ModelVersionMapper;
import com.example.ylysh.ml.LogisticRegressionTrainer;
import com.example.ylysh.ml.RiskFeatureExtractor;
import com.example.ylysh.ml.RiskFeatures;
import com.example.ylysh.ml.RiskModel;
import com.example.ylysh.ml.RiskSample;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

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
    /**
     * 重训建议门槛：设备事件与照片核验记录达到该量级时，新增的心率/跌倒/夜间开盒/取证维度
     * 才可能学到真实信号；否则这 4 维只能得到零权重，重训等于原地踏步。
     */
    private static final int DEVICE_MIN_EVENTS = 30;
    private static final int PHOTO_MIN_RECORDS = 20;
    /** 单次训练最多读取的设备事件数，防止误操作拖垮演示环境 */
    private static final int MAX_IOT_EVENTS = 20000;

    private static final DateTimeFormatter VERSION_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final VoiceRecordService voiceRecordService;
    private final ModelVersionMapper modelVersionMapper;
    private final ElderService elderService;
    private final ObjectMapper objectMapper;
    private final RiskFeatureExtractor featureExtractor = new RiskFeatureExtractor();
    private final LogisticRegressionTrainer trainer = new LogisticRegressionTrainer();

    /** 设备事件表，可选注入：缺表或单测不建库时训练退化为「无设备模态」 */
    @Autowired(required = false)
    private IotEventMapper iotEventMapper;

    @Value("${risk.model.path:./model/risk-model.json}")
    private String modelPath;

    private volatile RiskModel model;
    private volatile String lastError;
    private volatile String lastTrainAt;
    private volatile Map<String, Object> lastGate;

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
            int weights = loaded.getWeights() == null ? 0 : loaded.getWeights().length;
            if (weights > 0 && weights <= RiskFeatures.size()) {
                // 允许旧模型继续服务：特征集从 11 维扩到 15 维后，旧模型只使用它见过的维度，
                // 新增维度按均值处理。是否完整由 featureCoverage() 明确告知，不静默假装"已用多模态"。
                model = loaded;
                lastTrainAt = loaded.getTrainedAt();
                Map<String, Object> coverage = loaded.featureCoverage();
                if (Boolean.TRUE.equals(coverage.get("complete"))) {
                    log.info("风险模型加载成功，version={}，AUC={}，样本={}，特征集={}",
                            loaded.getVersion(),
                            loaded.getMetrics() == null ? "—" : loaded.getMetrics().getAuc(),
                            loaded.getDataset() == null ? "—" : loaded.getDataset().getTotal(),
                            RiskFeatures.VERSION);
                } else {
                    log.warn("风险模型加载成功但特征不完整（{}/{} 维，缺 {}），建议重新训练后再对外称多模态：{}",
                            coverage.get("covered"), coverage.get("total"), coverage.get("missing"), path);
                }
                registerLoadedModel(loaded);
            } else {
                log.warn("风险模型文件特征维度不匹配（{} 维，当前特征集 {} 维），已忽略：{}",
                        weights, RiskFeatures.size(), path);
            }
        } catch (Exception e) {
            lastError = "模型加载失败：" + e.getMessage();
            log.warn("风险模型加载失败，回退规则评分：{}", e.getMessage());
        }
    }

    /**
     * 使用数据库中的真实历史记录重新训练模型，训练结果先过质量门禁再决定是否上线。
     */
    public synchronized Map<String, Object> train() {
        return train(null, "系统");
    }

    /**
     * 带操作人的训练：保存版本记录，按门禁决定是否替换线上模型。
     *
     * @param operatorId   触发训练的用户ID，可为空（定时/系统触发）
     * @param operatorName 触发训练的用户名
     */
    @CacheEvict(value = "modelCard", allEntries = true)
    public synchronized Map<String, Object> train(Long operatorId, String operatorName) {
        LocalDateTime start = LocalDateTime.now();
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            List<VoiceRecord> records = voiceRecordService.list(Wrappers.<VoiceRecord>lambdaQuery()
                    .ge(VoiceRecord::getCreatedAt, start.minusDays(TRAIN_WINDOW_DAYS))
                    .orderByAsc(VoiceRecord::getCreatedAt)
                    .last("LIMIT " + MAX_TRAIN_RECORDS));
            Map<Long, List<VoiceRecord>> grouped = featureExtractor.groupByElder(records);
            // 设备事件与用药记录取同一时间窗：特征只回看样本时间点之前的部分，
            // 因此这里多取一天缓冲，避免边界事件被窗口截掉
            List<IotEvent> iotEvents = loadIotEvents(start.minusDays(TRAIN_WINDOW_DAYS + 1));
            Map<Long, List<IotEvent>> iotGrouped = featureExtractor.groupIotByElder(iotEvents);
            List<RiskSample> samples = featureExtractor.extractAll(grouped, iotGrouped);

            if (samples.size() < MIN_SAMPLES) {
                lastError = "可训练样本仅 " + samples.size() + " 条，至少需要 " + MIN_SAMPLES
                        + " 条已确认/漏服记录，请先积累或导入演示数据";
                log.warn("训练中止：{} 训练数据可得性：{}", lastError, dataReadiness());
                result.put("trained", false);
                result.put("message", lastError);
                result.put("sampleCount", samples.size());
                result.put("dataReadiness", dataReadiness());
                return result;
            }

            String version = "risk-lr-" + LocalDateTime.now().format(VERSION_FORMATTER);
            RiskModel trained = trainer.train(samples, version, LocalDateTime.now().format(TIME_FORMATTER));
            // 同一交叉验证口径下对比 GBDT 树桩，证明模型选型有依据（对比结果不参与线上推理）
            trained.setBenchmark(new com.example.ylysh.ml.GbdtTrainer()
                    .crossValidate(samples, LogisticRegressionTrainer.CV_FOLDS));
            // 数据质量与分群评估：让"整体指标"之外的偏差可见
            trained.setDataQuality(dataQuality(samples));
            trained.setGroupEvaluation(groupEvaluation(samples, trained));
            Gate gate = evaluateGate(trained);
            String status = gate.passed() ? "active" : "rejected";
            long duration = Duration.between(start, LocalDateTime.now()).toMillis();

            if (gate.passed()) {
                // 门禁通过才替换线上模型与文件，避免一次差训练覆盖可用模型
                archiveActiveVersions();
                persist(trained);
                model = trained;
                lastTrainAt = trained.getTrainedAt();
                lastError = null;
            } else {
                lastError = "新模型未通过质量门禁：" + gate.reason();
            }
            ModelVersion record = saveVersion(trained, status, gate, operatorId, operatorName, duration);
            lastGate = gateMap(gate, record);

            result.put("trained", true);
            result.put("activated", gate.passed());
            result.put("versionStatus", status);
            result.put("gate", lastGate);
            result.put("model", trained);
            result.put("dataReadiness", dataReadiness());
            result.put("card", card());
            result.put("message", "训练完成：" + trained.getDataset().getTotal() + " 条样本，测试集 AUC "
                    + trained.getMetrics().getAuc() + "，5 折 CV "
                    + (trained.getCrossValidation() == null ? "—" : trained.getCrossValidation().getMeanAuc())
                    + (gate.passed() ? "，已通过门禁并上线" : "，门禁未通过，仅保留为候选版本"));
            log.info("风险模型训练完成，version={}，samples={}，AUC={}，门禁={}，耗时={}ms",
                    version, trained.getDataset().getTotal(), trained.getMetrics().getAuc(),
                    gate.passed() ? "通过" : "未通过", duration);
        } catch (Exception e) {
            lastError = "训练失败：" + e.getMessage();
            result.put("trained", false);
            result.put("message", lastError);
            log.error("风险模型训练失败", e);
        }
        return result;
    }

    /** 模型版本列表（不含模型 JSON，避免响应过大） */
    public List<Map<String, Object>> versions() {
        try {
            return modelVersionMapper.selectList(Wrappers.<ModelVersion>lambdaQuery()
                            .orderByDesc(ModelVersion::getCreatedAt)
                            .orderByDesc(ModelVersion::getId)
                            .last("LIMIT 50"))
                    .stream()
                    .map(this::versionVo)
                    .collect(Collectors.toList());
        } catch (Exception e) {
            log.warn("模型版本读取失败：{}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 激活指定版本：用于回滚或人工启用候选版本。
     * 会把当前线上版本置为 archived，并同步替换本地模型文件与内存模型。
     */
    @CacheEvict(value = "modelCard", allEntries = true)
    public synchronized Map<String, Object> activateVersion(Long id, Long operatorId, String operatorName) {
        Map<String, Object> result = new LinkedHashMap<>();
        ModelVersion target = id == null ? null : modelVersionMapper.selectById(id);
        if (target == null || target.getModelJson() == null || target.getModelJson().isBlank()) {
            result.put("ok", false);
            result.put("message", "模型版本不存在或缺少可回滚的模型数据");
            return result;
        }
        try {
            RiskModel loaded = objectMapper.readValue(target.getModelJson(), RiskModel.class);
            if (loaded.getWeights() == null || loaded.getWeights().length != RiskFeatures.size()) {
                result.put("ok", false);
                result.put("message", "该版本模型维度与当前特征不一致，无法激活");
                return result;
            }
            archiveActiveVersions();
            target.setStatus("active");
            target.setActivatedAt(LocalDateTime.now());
            if (Integer.valueOf(1).equals(target.getGatePassed())) {
                target.setNote("人工切换上线");
            } else {
                target.setNote("人工强制启用（门禁未通过），操作人：" + (operatorName == null ? "—" : operatorName));
            }
            modelVersionMapper.updateById(target);
            persist(loaded);
            model = loaded;
            lastTrainAt = loaded.getTrainedAt();
            lastError = null;
            lastGate = Map.of(
                    "passed", Integer.valueOf(1).equals(target.getGatePassed()),
                    "reason", "已切换到版本 " + target.getVersion(),
                    "versionId", target.getId(),
                    "version", target.getVersion());
            result.put("ok", true);
            result.put("message", "已切换到版本 " + target.getVersion());
            result.put("card", card());
            log.info("模型版本切换：{} -> {}（操作人 {}）", target.getVersion(),
                    target.getStatus(), operatorName);
        } catch (Exception e) {
            result.put("ok", false);
            result.put("message", "版本激活失败：" + e.getMessage());
            log.error("模型版本激活失败", e);
        }
        return result;
    }

    /** 当前线上版本概要，未登记时返回空 */
    public Optional<ModelVersion> activeVersion() {
        try {
            return Optional.ofNullable(modelVersionMapper.selectOne(Wrappers.<ModelVersion>lambdaQuery()
                    .eq(ModelVersion::getStatus, "active")
                    .orderByDesc(ModelVersion::getActivatedAt)
                    .last("LIMIT 1")));
        } catch (Exception e) {
            return Optional.empty();
        }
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
     * <p>
     * 版本列表查询较频繁，加本地缓存；训练与版本切换时主动失效。
     */
    @Cacheable(value = "modelCard", key = "'card'")
    public Map<String, Object> card() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("trained", model != null);
        data.put("modelPath", Paths.get(modelPath).toAbsolutePath().toString());
        data.put("lastError", lastError);
        data.put("lastTrainAt", lastTrainAt);
        data.put("summary", summary());
        data.put("versions", versions());
        data.put("lastGate", lastGate);
        data.put("activeVersion", activeVersion().map(this::versionVo).orElse(null));

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("windowDays", TRAIN_WINDOW_DAYS);
        config.put("epochs", LogisticRegressionTrainer.EPOCHS);
        config.put("learningRate", LogisticRegressionTrainer.LEARNING_RATE);
        config.put("l2", LogisticRegressionTrainer.L2);
        config.put("testRatio", LogisticRegressionTrainer.TEST_RATIO);
        config.put("calibrationRatio", LogisticRegressionTrainer.CALIBRATION_RATIO);
        config.put("cvFolds", LogisticRegressionTrainer.CV_FOLDS);
        config.put("bootstrapIterations", LogisticRegressionTrainer.BOOTSTRAP_ITERATIONS);
        config.put("seed", LogisticRegressionTrainer.SEED);
        config.put("minSamples", MIN_SAMPLES);
        data.put("config", config);

        data.put("featureSetVersion", RiskFeatures.VERSION);
        data.put("featureKeys", RiskFeatures.KEYS);
        data.put("featureNames", RiskFeatures.NAMES);
        data.put("modalities", RiskFeatures.MODALITIES);
        // 数据可得性独立于模型卡展示：即使当前模型可用，也要让人看到"重训条件是否成熟"
        data.put("dataReadiness", dataReadiness());
        if (model != null) {
            data.put("model", model);
            data.put("featureCoverage", model.featureCoverage());
            List<String> notes = new ArrayList<>();
            notes.add("标签来自历史记录：已确认服药=0，疑似/严重漏服=1，待确认与需关注不参与训练");
            notes.add("每条样本只使用该次服药之前的历史计算特征，避免未来信息泄漏");
            notes.add("数据按 64% 训练 / 16% 校准 / 20% 测试三层切分，测试集全程不参与拟合、校准与阈值选择");
            notes.add("阈值只在训练集内部留出的校准集上按 F1 选取，避免测试集调参带来的乐观偏差");
            notes.add("Platt 校准让输出概率更接近真实漏服率，可用 Brier 分数与 ECE 复核");
            notes.add("5 折分层交叉验证报告 AUC 均值 ± 标准差，反映指标稳定性");
            notes.add("多口径验证：分层随机留出、按老人分组留出（新老人）、按时间外推（未来数据）");
            notes.add("Bootstrap 1000 次重采样给出测试集 AUC 的 95% 置信区间，样本越少区间越宽");
            notes.add("特征之间存在相关性，系数表示控制其他特征后的边际效应，不代表因果关系");
            notes.add("特征集 " + RiskFeatures.VERSION + "：11 维语音/行为 + 3 维设备（心率异常/跌倒/夜间开盒）"
                    + " + 1 维图像（取证不一致率）；缺失模态取 0 表示「无证据」，不是「低风险」");
            notes.add("多模态重训条件见 dataReadiness：设备事件与照片核验记录达到门槛前，"
                    + "新增维度只会得到零权重，不应据此宣称已具备多模态风险识别能力");
            data.put("notes", notes);
        } else {
            data.put("hint", lastError == null
                    ? "尚未训练：点击「训练模型」会读取最近 90 天的真实用药记录完成一次离线训练"
                    : lastError);
        }
        return data;
    }

    /**
     * 读取训练窗口内的设备事件。
     * <p>
     * 读不到时返回空列表并在日志里说明：本次训练的设备/图像维度全为 0，
     * 模型不是"用了多模态"，只是"这次没有多模态数据"。模型卡的特征覆盖度会如实反映。
     */
    private List<IotEvent> loadIotEvents(LocalDateTime from) {
        if (iotEventMapper == null) {
            return List.of();
        }
        try {
            return iotEventMapper.selectList(Wrappers.<IotEvent>lambdaQuery()
                    .ge(IotEvent::getCreateTime, from)
                    .orderByAsc(IotEvent::getCreateTime)
                    .last("LIMIT " + MAX_IOT_EVENTS));
        } catch (Exception e) {
            log.warn("读取设备事件失败，本次训练不含设备模态：{}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 训练数据可得性：按模态统计最近 90 天的可用样本量，并给出「现在该不该重训」的判断。
     * <p>
     * 存在的意义是把「模型没补上多模态」与「数据没到位」区分开。设备事件和照片核验记录
     * 太少时，新增维度在训练集里没有方差，重训只会得到零权重却让人误以为已经用了多模态；
     * 因此这里如实报告门槛是否达到，而不是静默出结果。
     */
    public Map<String, Object> dataReadiness() {
        LocalDateTime from = LocalDateTime.now().minusDays(TRAIN_WINDOW_DAYS);
        long labeledVoice = 0;
        long photoVerified = 0;
        long deviceEvents = 0;
        try {
            labeledVoice = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                    .ge(VoiceRecord::getCreatedAt, from)
                    .in(VoiceRecord::getStatus, List.of(VoiceRecord.STATUS_CONFIRMED,
                            VoiceRecord.STATUS_SUSPECTED, VoiceRecord.STATUS_SEVERE)));
            photoVerified = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                    .ge(VoiceRecord::getCreatedAt, from)
                    .isNotNull(VoiceRecord::getPhotoVerifyStatus));
        } catch (Exception e) {
            log.warn("读取语音上报数据失败，训练数据可得性按缺失处理：{}", e.getMessage());
        }
        if (iotEventMapper != null) {
            try {
                Number count = iotEventMapper.selectCount(Wrappers.<IotEvent>lambdaQuery()
                        .ge(IotEvent::getCreateTime, from));
                deviceEvents = count == null ? 0 : count.longValue();
            } catch (Exception e) {
                log.warn("读取设备事件失败，训练数据可得性按缺失处理：{}", e.getMessage());
            }
        }

        boolean voiceReady = labeledVoice >= MIN_SAMPLES;
        boolean deviceReady = deviceEvents >= DEVICE_MIN_EVENTS;
        boolean photoReady = photoVerified >= PHOTO_MIN_RECORDS;
        boolean retrainRecommended = voiceReady && deviceReady && photoReady;

        Map<String, Object> voice = new LinkedHashMap<>();
        voice.put("records", labeledVoice);
        voice.put("threshold", MIN_SAMPLES);
        voice.put("ready", voiceReady);
        Map<String, Object> device = new LinkedHashMap<>();
        device.put("events", deviceEvents);
        device.put("threshold", DEVICE_MIN_EVENTS);
        device.put("ready", deviceReady);
        Map<String, Object> photo = new LinkedHashMap<>();
        photo.put("verifiedRecords", photoVerified);
        photo.put("threshold", PHOTO_MIN_RECORDS);
        photo.put("ready", photoReady);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", TRAIN_WINDOW_DAYS);
        data.put("voiceBehavior", voice);
        data.put("device", device);
        data.put("photo", photo);
        data.put("retrainRecommended", retrainRecommended);
        data.put("message", retrainRecommended
                ? "各模态数据量已达到重训门槛，可执行一次完整重训"
                : "暂不建议重训：新增维度缺少足够样本，先接入设备/照片数据，否则重训不会带来真实收益");
        return data;
    }

    public String summary() {
        RiskModel current = model;
        if (current == null) {
            return "MedGuard-RiskEngine v1（规则评分 · 未训练模型）";
        }
        double auc = current.getMetrics() == null ? 0 : current.getMetrics().getAuc();
        String ci = current.getAucCiLower() == null || current.getAucCiUpper() == null
                ? ""
                : "，95% CI " + current.getAucCiLower() + "~" + current.getAucCiUpper();
        double cvMean = current.getCrossValidation() == null ? auc : current.getCrossValidation().getMeanAuc();
        return "MedGuard-RiskEngine " + current.getVersion() + "（逻辑回归 + Platt 校准 · 测试集 AUC "
                + auc + ci + " · 5 折 CV " + cvMean + "）";
    }

    /**
     * 训练数据质量报告：样本量、正负比、时间跨度、重复样本与标签口径。
     */
    private Map<String, Object> dataQuality(List<RiskSample> samples) {
        long positives = samples.stream().filter(sample -> sample.label() == 1).count();
        long negatives = samples.size() - positives;
        LocalDateTime min = null;
        LocalDateTime max = null;
        Set<String> keys = new HashSet<>();
        int duplicates = 0;
        for (RiskSample sample : samples) {
            if (sample.time() != null) {
                if (min == null || sample.time().isBefore(min)) {
                    min = sample.time();
                }
                if (max == null || sample.time().isAfter(max)) {
                    max = sample.time();
                }
            }
            String key = sample.elderId() + "#" + sample.time();
            if (!keys.add(key)) {
                duplicates++;
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", samples.size());
        data.put("positives", (int) positives);
        data.put("negatives", (int) negatives);
        data.put("positiveRate", samples.isEmpty() ? 0
                : Math.round(positives * 10000.0 / samples.size()) / 10000.0);
        data.put("start", min == null ? null : min.format(TIME_FORMATTER));
        data.put("end", max == null ? null : max.format(TIME_FORMATTER));
        data.put("duplicateCount", duplicates);
        data.put("elderCount", samples.stream()
                .map(RiskSample::elderId).filter(java.util.Objects::nonNull).distinct().count());
        data.put("labelDefinition", "已确认服药=0，疑似/严重漏服=1；待确认与需关注不参与训练");
        data.put("leakageGuard", "每条样本只使用该次服药之前的历史计算特征，标签窗口不参与特征计算");
        List<String> warnings = new ArrayList<>();
        if (positives < 10) {
            warnings.add("正样本仅 " + positives + " 条，召回率波动会较大，建议继续积累漏服记录");
        }
        if (duplicates > 0) {
            warnings.add("检测到 " + duplicates + " 条重复样本（同老人同一时间点），已参与训练但建议核查数据源");
        }
        data.put("warnings", warnings);
        return data;
    }

    /**
     * 分群评估：按年龄段拆分，输出各子群 AUC/召回并标出最差子群。
     * 整体 AUC 容易掩盖少数群体的退化，分群指标用于上线前复核公平性。
     */
    private Map<String, Object> groupEvaluation(List<RiskSample> samples, RiskModel model) {
        Map<Long, List<RiskSample>> byElder = samples.stream()
                .filter(sample -> sample.elderId() != null)
                .collect(Collectors.groupingBy(RiskSample::elderId));
        Map<String, List<RiskSample>> groups = new LinkedHashMap<>();
        groups.put("70 岁以下", new ArrayList<>());
        groups.put("70-79 岁", new ArrayList<>());
        groups.put("80 岁及以上", new ArrayList<>());
        groups.put("年龄未知", new ArrayList<>());
        for (Map.Entry<Long, List<RiskSample>> entry : byElder.entrySet()) {
            Elder elder = null;
            try {
                elder = elderService.getById(entry.getKey());
            } catch (Exception ignored) {
                // 老人档案缺失时归入"年龄未知"，不影响整体训练
            }
            Integer age = elder == null ? null : elder.getAge();
            String label = age == null ? "年龄未知"
                    : age < 70 ? "70 岁以下" : age < 80 ? "70-79 岁" : "80 岁及以上";
            groups.computeIfAbsent(label, key -> new ArrayList<>()).addAll(entry.getValue());
        }
        List<Map<String, Object>> items = new ArrayList<>();
        Map<String, Object> worst = null;
        double worstAuc = Double.MAX_VALUE;
        for (Map.Entry<String, List<RiskSample>> entry : groups.entrySet()) {
            List<RiskSample> groupSamples = entry.getValue();
            if (groupSamples.isEmpty()) {
                continue;
            }
            long positives = groupSamples.stream().filter(sample -> sample.label() == 1).count();
            double auc = auc(groupSamples, model);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", entry.getKey());
            item.put("samples", groupSamples.size());
            item.put("positives", (int) positives);
            item.put("auc", auc < 0 ? null : Math.round(auc * 10000) / 10000.0);
            item.put("recall", Math.round(recall(groupSamples, model) * 10000) / 10000.0);
            item.put("reliable", groupSamples.size() >= 5 && positives >= 2);
            items.add(item);
            if (Boolean.TRUE.equals(item.get("reliable")) && auc >= 0 && auc < worstAuc) {
                worstAuc = auc;
                worst = item;
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("groups", items);
        data.put("worst", worst);
        data.put("note", worst == null
                ? "分群样本不足，暂不给出最差子群结论"
                : "最差子群为「" + worst.get("name") + "」，AUC " + worst.get("auc")
                        + "；若明显低于整体指标，建议补充该群体的训练数据");
        return data;
    }

    private double auc(List<RiskSample> samples, RiskModel model) {
        List<double[]> pairs = new ArrayList<>();
        int positives = 0;
        for (RiskSample sample : samples) {
            double score = model.predict(sample.features());
            pairs.add(new double[]{score, sample.label()});
            positives += sample.label();
        }
        int total = pairs.size();
        if (positives == 0 || positives == total) {
            return -1;
        }
        pairs.sort(Comparator.comparingDouble(pair -> pair[0]));
        double rankSum = 0;
        int index = 0;
        while (index < total) {
            int end = index;
            while (end + 1 < total
                    && Math.abs(pairs.get(end + 1)[0] - pairs.get(index)[0]) < 1e-9) {
                end++;
            }
            double rank = (index + 1 + end + 1) / 2.0;
            for (int cursor = index; cursor <= end; cursor++) {
                if (pairs.get(cursor)[1] == 1) {
                    rankSum += rank;
                }
            }
            index = end + 1;
        }
        return (rankSum - positives * (positives + 1) / 2.0) / (positives * (total - positives));
    }

    private double recall(List<RiskSample> samples, RiskModel model) {
        double threshold = model.getBestThreshold() > 0 ? model.getBestThreshold() : 0.5;
        long positives = 0;
        long hits = 0;
        for (RiskSample sample : samples) {
            if (sample.label() != 1) {
                continue;
            }
            positives++;
            if (model.predict(sample.features()) >= threshold) {
                hits++;
            }
        }
        return positives == 0 ? 0 : hits * 1.0 / positives;
    }

    private void registerLoadedModel(RiskModel loaded) {
        try {
            Long count = modelVersionMapper.selectCount(Wrappers.<ModelVersion>lambdaQuery());
            if (count != null && count > 0) {
                return;
            }
            ModelVersion record = buildVersion(loaded, "active", "启动时自动登记已有模型文件", true);
            record.setActivatedAt(LocalDateTime.now());
            modelVersionMapper.insert(record);
            log.info("已将现有模型文件登记为版本：{}", loaded.getVersion());
        } catch (Exception e) {
            log.warn("登记现有模型版本失败：{}", e.getMessage());
        }
    }

    /**
     * 质量门禁：首次训练要求 AUC 与交叉验证均达到 0.60；
     * 已有线上模型时，候选版本交叉验证不得比线上低 0.02 以上，且测试集 AUC 不低于 0.55。
     */
    private Gate evaluateGate(RiskModel candidate) {
        double auc = candidate.getMetrics() == null ? 0 : candidate.getMetrics().getAuc();
        double cv = candidate.getCrossValidation() == null ? auc : candidate.getCrossValidation().getMeanAuc();
        Optional<ModelVersion> active = activeVersion();
        if (active.isEmpty()) {
            boolean passed = auc >= 0.6 && cv >= 0.6;
            return new Gate(passed,
                    passed
                            ? "首次训练：测试集 AUC " + auc + "、5 折 CV " + cv + " 均达到 0.60 基线"
                            : "首次训练：测试集 AUC 或 5 折 CV 低于 0.60 基线，暂不上线",
                    cv, auc, null);
        }
        ModelVersion baseline = active.get();
        double baseCv = baseline.getCvMeanAuc() == null
                ? (baseline.getAuc() == null ? 0 : baseline.getAuc())
                : baseline.getCvMeanAuc();
        boolean passed = cv >= baseCv - 0.02 && auc >= 0.55;
        return new Gate(passed,
                passed
                        ? "相对线上版本 " + baseline.getVersion() + "（CV " + baseCv + "）无明显退化"
                        : "5 折 CV 低于线上版本 0.02 以上或测试集 AUC 低于 0.55，拒绝上线",
                cv, auc, baseCv);
    }

    /** 把当前线上版本全部归档，保证同一时刻最多一个 active */
    private void archiveActiveVersions() {
        try {
            modelVersionMapper.update(null, Wrappers.<ModelVersion>lambdaUpdate()
                    .eq(ModelVersion::getStatus, "active")
                    .set(ModelVersion::getStatus, "archived"));
        } catch (Exception e) {
            log.warn("归档旧模型版本失败：{}", e.getMessage());
        }
    }

    private ModelVersion saveVersion(RiskModel trained, String status, Gate gate,
                                     Long operatorId, String operatorName, long durationMs) {
        try {
            ModelVersion record = buildVersion(trained, status, gate.reason(), gate.passed());
            record.setTrainDurationMs(durationMs);
            record.setOperatorId(operatorId);
            record.setOperatorName(operatorName == null ? "系统" : operatorName);
            if ("active".equals(status)) {
                record.setActivatedAt(LocalDateTime.now());
            }
            modelVersionMapper.insert(record);
            return record;
        } catch (Exception e) {
            log.warn("模型版本入库失败：{}", e.getMessage());
            return null;
        }
    }

    private ModelVersion buildVersion(RiskModel trained, String status, String gateResult, boolean gatePassed) {
        ModelVersion record = new ModelVersion();
        record.setVersion(trained.getVersion());
        record.setStatus(status);
        record.setAlgorithm(trained.getAlgorithm());
        record.setTrainedAt(trained.getTrainedAt());
        record.setAuc(trained.getMetrics() == null ? null : trained.getMetrics().getAuc());
        record.setAucCiLower(trained.getAucCiLower());
        record.setAucCiUpper(trained.getAucCiUpper());
        record.setCvMeanAuc(trained.getCrossValidation() == null ? null : trained.getCrossValidation().getMeanAuc());
        record.setCvStdAuc(trained.getCrossValidation() == null ? null : trained.getCrossValidation().getStdAuc());
        record.setRecallValue(trained.getBestMetrics() == null ? null : trained.getBestMetrics().getRecall());
        record.setPrecisionValue(trained.getBestMetrics() == null ? null : trained.getBestMetrics().getPrecision());
        record.setF1Value(trained.getBestMetrics() == null ? null : trained.getBestMetrics().getF1());
        record.setBrierAfter(trained.getCalibration() == null ? null : trained.getCalibration().getBrierAfter());
        record.setSampleTotal(trained.getDataset() == null ? null : trained.getDataset().getTotal());
        record.setSamplePositives(trained.getDataset() == null ? null : trained.getDataset().getPositives());
        record.setGateResult(gateResult);
        record.setGatePassed(gatePassed ? 1 : 0);
        record.setCreatedAt(LocalDateTime.now());
        try {
            record.setModelJson(objectMapper.writeValueAsString(trained));
        } catch (Exception e) {
            log.warn("模型 JSON 序列化失败：{}", e.getMessage());
        }
        return record;
    }

    private Map<String, Object> gateMap(Gate gate, ModelVersion record) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("passed", gate.passed());
        data.put("reason", gate.reason());
        data.put("candidateAuc", gate.candidateAuc());
        data.put("candidateCvAuc", gate.candidateCv());
        data.put("baselineCvAuc", gate.baselineCv());
        data.put("versionId", record == null ? null : record.getId());
        data.put("version", record == null ? null : record.getVersion());
        return data;
    }

    private Map<String, Object> versionVo(ModelVersion record) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", record.getId());
        item.put("version", record.getVersion());
        item.put("status", record.getStatus());
        item.put("statusLabel", switch (record.getStatus() == null ? "" : record.getStatus()) {
            case "active" -> "线上运行";
            case "candidate" -> "候选版本";
            case "rejected" -> "门禁未通过";
            case "archived" -> "历史版本";
            default -> "未知";
        });
        item.put("auc", record.getAuc());
        item.put("aucCiLower", record.getAucCiLower());
        item.put("aucCiUpper", record.getAucCiUpper());
        item.put("cvMeanAuc", record.getCvMeanAuc());
        item.put("cvStdAuc", record.getCvStdAuc());
        item.put("recall", record.getRecallValue());
        item.put("precision", record.getPrecisionValue());
        item.put("f1", record.getF1Value());
        item.put("brierAfter", record.getBrierAfter());
        item.put("sampleTotal", record.getSampleTotal());
        item.put("samplePositives", record.getSamplePositives());
        item.put("trainDurationMs", record.getTrainDurationMs());
        item.put("operatorName", record.getOperatorName());
        item.put("gateResult", record.getGateResult());
        item.put("gatePassed", Integer.valueOf(1).equals(record.getGatePassed()));
        item.put("note", record.getNote());
        item.put("createdAt", record.getCreatedAt());
        item.put("activatedAt", record.getActivatedAt());
        return item;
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

    /** 质量门禁结果 */
    private record Gate(boolean passed, String reason, double candidateCv,
                        double candidateAuc, Double baselineCv) {
    }
}
