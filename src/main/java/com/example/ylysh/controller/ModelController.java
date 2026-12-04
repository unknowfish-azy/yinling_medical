package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.ModelDriftService;
import com.example.ylysh.service.ModelEvaluationService;
import com.example.ylysh.service.ModelTrainTaskService;
import com.example.ylysh.service.RiskModelService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * AI 风险模型中心：模型卡、离线训练与独立评测报告。
 * <p>
 * 训练数据来自 voice_report 真实历史记录，训练产物落盘后可随应用发布，
 * 便于比赛现场重复训练与复核指标。
 */
@RestController
@RequestMapping("/api/model")
@RequiredArgsConstructor
public class ModelController {

    private final RiskModelService riskModelService;
    private final ModelEvaluationService modelEvaluationService;
    private final ModelTrainTaskService modelTrainTaskService;
    private final ModelDriftService modelDriftService;
    private final AuditLogService auditLogService;

    /** 模型卡：训练状态、AUC/召回/混淆矩阵、ROC、特征重要度 */
    @GetMapping("/card")
    public Result<Map<String, Object>> card() {
        Map<String, Object> data = riskModelService.card();
        // 模型卡附带最近 7 天的特征漂移概况，便于在同一个页面判断"是否需要重训"
        data.put("drift", modelDriftService.analyze(7));
        return Result.ok(data);
    }

    /** 特征漂移监控：PSI 分布偏移与重训建议 */
    @GetMapping("/drift")
    public Result<Map<String, Object>> drift() {
        return Result.ok(modelDriftService.analyze(7));
    }

    /** 漂移历史趋势：按周回看，用于观察指标是否持续恶化 */
    @GetMapping("/drift/history")
    public Result<Map<String, Object>> driftHistory(
            @RequestParam(defaultValue = "8") int weeks) {
        return Result.ok(modelDriftService.history(weeks));
    }

    /**
     * 独立评测：按时间留出最近 20% 样本，用线上模型重新打分，
     * 输出 AUC、Precision/Recall/F1、Brier 分数、校准表与分档回测。
     */
    @GetMapping("/evaluation")
    public Result<Map<String, Object>> evaluation() {
        Map<String, Object> data = modelEvaluationService.evaluate();
        auditLogService.record("model.risk.evaluate", "risk_model", null,
                "模型独立评测：" + data.getOrDefault("message", data.get("verdict")), null);
        return Result.ok(data);
    }

    /** 触发一次离线训练并返回最新模型卡（同步，小样本场景使用） */
    @PostMapping("/train")
    public Result<Map<String, Object>> train() {
        Map<String, Object> result = riskModelService.train(UserContext.getUserId(), operatorName());
        auditLogService.record("model.risk.train", "risk_model", null,
                "离线训练用药风险模型：" + result.get("message")
                        + "｜门禁：" + gateReason(result), null);
        if (!Boolean.TRUE.equals(result.get("trained"))) {
            return Result.ok(result);
        }
        return Result.ok(riskModelService.card());
    }

    /** 异步训练：立即返回任务号，前端轮询 /train-status */
    @PostMapping("/train-async")
    public Result<Map<String, Object>> trainAsync() {
        Map<String, Object> result = modelTrainTaskService.start(UserContext.getUserId(), operatorName());
        if (Boolean.TRUE.equals(result.get("started"))) {
            auditLogService.record("model.risk.train.async", "risk_model", null,
                    "发起异步训练任务：" + operatorName(), null);
        }
        return Result.ok(result);
    }

    /** 异步训练进度 */
    @GetMapping("/train-status")
    public Result<Map<String, Object>> trainStatus() {
        return Result.ok(modelTrainTaskService.status());
    }

    /** 模型版本列表（含门禁结论与历史版本） */    @GetMapping("/versions")
    public Result<List<Map<String, Object>>> versions() {
        return Result.ok(riskModelService.versions());
    }

    /** 激活指定版本：用于回滚到历史模型或人工启用候选版本 */
    @PostMapping("/versions/{id}/activate")
    public Result<Map<String, Object>> activateVersion(@PathVariable Long id) {
        Map<String, Object> result = riskModelService.activateVersion(id, UserContext.getUserId(), operatorName());
        auditLogService.record("model.risk.activate", "model_version", id,
                "切换模型版本：" + result.get("message"), null);
        return Boolean.TRUE.equals(result.get("ok")) ? Result.ok(result) : Result.fail((String) result.get("message"));
    }

    private String operatorName() {
        String role = UserContext.getRole();
        String label = switch (role == null ? "" : role) {
            case UserContext.ROLE_COMMUNITY -> "社区用户";
            case UserContext.ROLE_FAMILY -> "家属";
            case UserContext.ROLE_ELDER -> "老人端";
            case UserContext.ROLE_ADMIN -> "管理员";
            default -> "用户";
        };
        return label + "#" + UserContext.getUserId();
    }

    private String gateReason(Map<String, Object> result) {
        Object gate = result.get("gate");
        if (gate instanceof Map<?, ?> gateMap) {
            return String.valueOf(gateMap.get("reason"));
        }
        return "—";
    }
}
