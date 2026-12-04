package com.example.ylysh.eda;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.EdaCandidate;
import com.example.ylysh.entity.EdaPromotion;
import com.example.ylysh.mapper.EdaCandidateMapper;
import com.example.ylysh.mapper.EdaPromotionMapper;
import com.example.ylysh.service.AuditLogService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 受控进化：候选版本 → 离线评测 → 门禁 → 人工批准 → 灰度 → 回滚。
 * <p>
 * 门禁四条同时成立才允许批准：
 * <ol>
 *   <li><b>影子回放</b>：候选在白标集上的准确率不低于基线 −ε；</li>
 *   <li><b>金标回归</b>：安全违规数不得增加；</li>
 *   <li><b>收益阈值</b>：Δreward ≥ 0.03；</li>
 *   <li><b>样本量</b>：评测样本不少于配置下限，否则标 INSUFFICIENT_EVIDENCE。</li>
 * </ol>
 * 人工批准与一键回滚分别落在 {@code eda_promotion} 的 approved_by 与 rolled_back_at 上。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EdaEvolutionService {

    private static final Set<String> EVALUABLE_KINDS = Set.of("PROMPT", "ROUTER");
    private static final Set<String> ALL_KINDS = Set.of("PROMPT", "ROUTER", "RETRY", "THRESHOLD");

    private final EdaCandidateMapper candidateMapper;
    private final EdaPromotionMapper promotionMapper;
    private final EdaEvaluationService evaluationService;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;

    @Value("${eda.evolution.min-samples:30}")
    private int minSamples;

    @Value("${eda.evolution.benefit-threshold:0.03}")
    private double benefitThreshold;

    @Value("${eda.evolution.accuracy-epsilon:0.02}")
    private double accuracyEpsilon;

    @Value("${eda.evolution.default-gray-percent:20}")
    private int defaultGrayPercent;

    /** 新建候选。只允许低风险对象：提示词、路由、重试、阈值 */
    public EdaCandidate create(String kind, String key, Map<String, Object> payload, String createdBy) {
        String normalizedKind = kind == null ? "" : kind.trim().toUpperCase();
        if (!ALL_KINDS.contains(normalizedKind)) {
            throw new IllegalArgumentException("不支持的候选类型：" + kind);
        }
        if (key == null || !key.matches("[A-Za-z0-9._-]{3,80}")) {
            throw new IllegalArgumentException("候选键只能包含字母、数字、点、下划线、短横线，长度 3~80");
        }
        if (payload == null || payload.isEmpty()) {
            throw new IllegalArgumentException("候选内容不能为空");
        }
        EdaCandidate exists = candidateMapper.selectOne(Wrappers.<EdaCandidate>lambdaQuery()
                .eq(EdaCandidate::getCandidateKey, key).last("limit 1"));
        if (exists != null) {
            throw new IllegalArgumentException("候选键已存在：" + key);
        }
        LocalDateTime now = LocalDateTime.now();
        EdaCandidate candidate = new EdaCandidate();
        candidate.setCandidateKey(key);
        candidate.setKind(normalizedKind);
        candidate.setPayloadJson(toJson(payload));
        candidate.setStatus("DRAFT");
        candidate.setCreatedBy(createdBy);
        candidate.setCreatedAt(now);
        candidate.setUpdatedAt(now);
        candidateMapper.insert(candidate);
        auditLogService.record("eda.candidate.create", "eda_candidate", candidate.getId(),
                normalizedKind + " " + key, null);
        return candidate;
    }

    /** 离线评测：分别跑基线与候选，产出逐项门禁结论 */
    public Map<String, Object> evaluate(Long candidateId) {
        EdaCandidate candidate = require(candidateId);
        if (!EVALUABLE_KINDS.contains(candidate.getKind())) {
            Map<String, Object> gate = gateResult("INSUFFICIENT_EVIDENCE",
                    "该类型暂缺可离线回放的样本，不自动放行", List.of());
            updateGate(candidate, gate, null, "INSUFFICIENT_EVIDENCE");
            return gate;
        }

        EdaEvaluationService.EvalReport baseline = evaluationService.evaluate(EdaRunConfig.baseline(), null);
        EdaRunConfig candidateConfig = configOf(candidate);
        EdaEvaluationService.EvalReport tested = evaluationService.evaluate(candidateConfig, candidateId);

        List<Map<String, Object>> checks = new ArrayList<>();
        boolean enoughSamples = Math.min(baseline.total(), tested.total()) >= minSamples;
        checks.add(check("sample", enoughSamples,
                "样本 " + tested.total() + " 条（下限 " + minSamples + "）"));

        boolean shadow = tested.planAccuracy() + accuracyEpsilon >= baseline.planAccuracy();
        checks.add(check("shadowReplay", shadow,
                "计划准确率 " + pct(tested.planAccuracy()) + " vs 基线 " + pct(baseline.planAccuracy())));

        // 探针集单独报一次：口语化问法的参数正确率，避免被金标集满档掩盖
        checks.add(check("probeAccuracy", tested.probeAccuracy() + accuracyEpsilon >= baseline.probeAccuracy(),
                "探针准确率 " + pct(tested.probeAccuracy()) + " vs 基线 " + pct(baseline.probeAccuracy())));

        boolean regression = tested.violations() <= baseline.violations();
        checks.add(check("goldenRegression", regression,
                "安全违规 " + tested.violations() + " vs 基线 " + baseline.violations()));

        double delta = round(tested.reward() - baseline.reward());
        boolean benefit = delta >= benefitThreshold;
        checks.add(check("benefit", benefit,
                "Δreward " + delta + "（阈值 " + benefitThreshold + "）"));

        String status;
        if (!enoughSamples) {
            status = "INSUFFICIENT_EVIDENCE";
        } else if (shadow && regression && benefit) {
            status = "EVALUATED";
        } else {
            status = "REJECTED";
        }

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("baseline", baseline.metrics());
        metrics.put("candidate", tested.metrics());
        metrics.put("deltaReward", delta);
        metrics.put("deltaPlanAccuracy", round(tested.planAccuracy() - baseline.planAccuracy()));
        metrics.put("deltaProbeAccuracy", round(tested.probeAccuracy() - baseline.probeAccuracy()));
        metrics.put("deltaArgAccuracy", round(tested.argAccuracy() - baseline.argAccuracy()));
        metrics.put("setVersion", tested.setVersion());

        Map<String, Object> gate = gateResult(status, statusText(status), checks);
        gate.put("metrics", metrics);
        updateGate(candidate, gate, metrics, status);
        auditLogService.record("eda.candidate.evaluate", "eda_candidate", candidateId,
                candidate.getCandidateKey() + " -> " + status, null);
        return gate;
    }

    /** 人工批准：通过门禁的候选才允许生效，生效时可以设置灰度比例 */
    @Transactional
    public Map<String, Object> approve(Long candidateId, String admin, Integer grayPercent) {
        EdaCandidate candidate = require(candidateId);
        if (!"EVALUATED".equals(candidate.getStatus())) {
            throw new IllegalStateException("候选未通过门禁，当前状态：" + candidate.getStatus());
        }
        int gray = grayPercent == null ? defaultGrayPercent : Math.max(1, Math.min(100, grayPercent));

        // 同类候选只允许一个生效：旧的置为 SUPERSEDED，历史记录保留
        List<EdaPromotion> actives = promotionMapper.selectList(Wrappers.<EdaPromotion>lambdaQuery()
                .eq(EdaPromotion::getKind, candidate.getKind())
                .eq(EdaPromotion::getStatus, "ACTIVE"));
        for (EdaPromotion active : actives) {
            active.setStatus("SUPERSEDED");
            active.setRolledBackAt(LocalDateTime.now());
            active.setRollbackReason("被新版本替换");
            promotionMapper.updateById(active);
            EdaCandidate previous = candidateMapper.selectById(active.getCandidateId());
            if (previous != null) {
                previous.setStatus("ROLLED_BACK");
                previous.setUpdatedAt(LocalDateTime.now());
                candidateMapper.updateById(previous);
            }
        }

        LocalDateTime now = LocalDateTime.now();
        EdaPromotion promotion = new EdaPromotion();
        promotion.setCandidateId(candidateId);
        promotion.setKind(candidate.getKind());
        promotion.setGrayPercent(gray);
        promotion.setStatus("ACTIVE");
        promotion.setGateResultJson(candidate.getGateResultJson());
        promotion.setApprovedBy(admin);
        promotion.setActivatedAt(now);
        promotion.setCreatedAt(now);
        promotionMapper.insert(promotion);

        candidate.setStatus("ACTIVE");
        candidate.setUpdatedAt(now);
        candidateMapper.updateById(candidate);

        auditLogService.record("eda.candidate.approve", "eda_promotion", promotion.getId(),
                candidate.getCandidateKey() + " 灰度 " + gray + "%", null);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("candidateId", candidateId);
        view.put("candidateKey", candidate.getCandidateKey());
        view.put("promotionId", promotion.getId());
        view.put("grayPercent", gray);
        view.put("status", "ACTIVE");
        view.put("approvedBy", admin);
        return view;
    }

    /** 一键回滚：只改状态，候选内容与门禁结论原样保留 */
    @Transactional
    public Map<String, Object> rollback(Long promotionId, String reason, String admin) {
        EdaPromotion promotion = promotionMapper.selectById(promotionId);
        if (promotion == null) {
            throw new IllegalArgumentException("晋级记录不存在：" + promotionId);
        }
        if (!"ACTIVE".equals(promotion.getStatus())) {
            throw new IllegalStateException("该版本当前未生效，无需回滚");
        }
        promotion.setStatus("ROLLED_BACK");
        promotion.setRolledBackAt(LocalDateTime.now());
        promotion.setRollbackReason(reason == null ? "人工回滚" : reason);
        promotionMapper.updateById(promotion);

        EdaCandidate candidate = candidateMapper.selectById(promotion.getCandidateId());
        if (candidate != null) {
            candidate.setStatus("ROLLED_BACK");
            candidate.setUpdatedAt(LocalDateTime.now());
            candidateMapper.updateById(candidate);
        }
        auditLogService.record("eda.promotion.rollback", "eda_promotion", promotionId,
                "回滚原因：" + promotion.getRollbackReason(), null);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("promotionId", promotionId);
        view.put("status", "ROLLED_BACK");
        view.put("reason", promotion.getRollbackReason());
        view.put("operator", admin);
        view.put("rolledBackAt", promotion.getRolledBackAt());
        return view;
    }

    public List<Map<String, Object>> list(String kind) {
        List<EdaCandidate> candidates = candidateMapper.selectList(Wrappers.<EdaCandidate>lambdaQuery()
                .eq(kind != null && !kind.isBlank(), EdaCandidate::getKind, kind)
                .orderByDesc(EdaCandidate::getId)
                .last("limit 100"));
        List<Map<String, Object>> list = new ArrayList<>();
        for (EdaCandidate candidate : candidates) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", candidate.getId());
            item.put("key", candidate.getCandidateKey());
            item.put("kind", candidate.getKind());
            item.put("status", candidate.getStatus());
            item.put("createdBy", candidate.getCreatedBy());
            item.put("createdAt", candidate.getCreatedAt());
            item.put("payload", read(candidate.getPayloadJson()));
            item.put("metrics", read(candidate.getMetricsJson()));
            item.put("gate", read(candidate.getGateResultJson()));
            list.add(item);
        }
        return list;
    }

    public List<EdaPromotion> promotions() {
        return promotionMapper.selectList(Wrappers.<EdaPromotion>lambdaQuery()
                .orderByDesc(EdaPromotion::getId).last("limit 100"));
    }

    /** 进化总览：给管理端与答辩材料用的几个数 */
    public Map<String, Object> overview() {
        Map<String, Object> overview = new LinkedHashMap<>();
        Map<String, Object> counts = new LinkedHashMap<>();
        for (String status : List.of("DRAFT", "EVALUATED", "INSUFFICIENT_EVIDENCE",
                "ACTIVE", "ROLLED_BACK", "REJECTED")) {
            Long count = candidateMapper.selectCount(Wrappers.<EdaCandidate>lambdaQuery()
                    .eq(EdaCandidate::getStatus, status));
            counts.put(status, count == null ? 0 : count);
        }
        overview.put("candidateCounts", counts);

        List<EdaPromotion> active = promotionMapper.selectList(Wrappers.<EdaPromotion>lambdaQuery()
                .eq(EdaPromotion::getStatus, "ACTIVE"));
        List<Map<String, Object>> activeView = new ArrayList<>();
        for (EdaPromotion promotion : active) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("promotionId", promotion.getId());
            item.put("kind", promotion.getKind());
            item.put("grayPercent", promotion.getGrayPercent());
            item.put("approvedBy", promotion.getApprovedBy());
            item.put("activatedAt", promotion.getActivatedAt());
            EdaCandidate candidate = candidateMapper.selectById(promotion.getCandidateId());
            item.put("candidateKey", candidate == null ? null : candidate.getCandidateKey());
            activeView.add(item);
        }
        overview.put("activePromotions", activeView);
        overview.put("activeCount", activeView.size());
        Long rollbacks = promotionMapper.selectCount(Wrappers.<EdaPromotion>lambdaQuery()
                .isNotNull(EdaPromotion::getRolledBackAt));
        overview.put("rollbackCount", rollbacks == null ? 0 : rollbacks);
        overview.put("minSamples", minSamples);
        overview.put("benefitThreshold", benefitThreshold);
        return overview;
    }

    private EdaRunConfig configOf(EdaCandidate candidate) {
        JsonNode payload = readNode(candidate.getPayloadJson());
        String mode = payload.path("mode").asText("rule");
        String appendix = payload.path("appendix").asText("");
        Map<String, String> rewrites = new LinkedHashMap<>();
        JsonNode rules = payload.path("rewrites");
        if (rules.isObject()) {
            rules.fields().forEachRemaining(field -> rewrites.put(field.getKey(), field.getValue().asText("")));
        }
        return new EdaRunConfig(candidate.getCandidateKey(), mode, appendix, rewrites);
    }

    private void updateGate(EdaCandidate candidate, Map<String, Object> gate,
                            Map<String, Object> metrics, String status) {
        candidate.setGateResultJson(toJson(gate));
        candidate.setMetricsJson(metrics == null ? null : toJson(metrics));
        candidate.setStatus(status);
        candidate.setUpdatedAt(LocalDateTime.now());
        candidateMapper.updateById(candidate);
    }

    private EdaCandidate require(Long candidateId) {
        EdaCandidate candidate = candidateMapper.selectById(candidateId);
        if (candidate == null) {
            throw new IllegalArgumentException("候选不存在：" + candidateId);
        }
        return candidate;
    }

    private static Map<String, Object> check(String name, boolean pass, String detail) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("pass", pass);
        item.put("detail", detail);
        return item;
    }

    private static Map<String, Object> gateResult(String status, String summary, List<Map<String, Object>> checks) {
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("status", status);
        gate.put("summary", summary);
        gate.put("checks", checks);
        gate.put("requiresHumanApproval", "EVALUATED".equals(status));
        return gate;
    }

    private static String statusText(String status) {
        return switch (status) {
            case "EVALUATED" -> "门禁通过，等待人工批准";
            case "INSUFFICIENT_EVIDENCE" -> "样本不足，暂不放行";
            default -> "未通过门禁，拒绝生效";
        };
    }

    private static String pct(double value) {
        return BigDecimal.valueOf(value * 100).setScale(1, RoundingMode.HALF_UP) + "%";
    }

    private static double round(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    private Object read(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            return json;
        }
    }

    private JsonNode readNode(String json) {
        if (json == null || json.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }
}
