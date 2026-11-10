package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.RiskModelService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * AI 风险模型中心：模型卡、离线训练与评测报告。
 * <p>
 * 训练数据来自 voice_report 真实历史记录，训练产物落盘后可随应用发布，
 * 便于比赛现场重复训练与复核指标。
 */
@RestController
@RequestMapping("/api/model")
@RequiredArgsConstructor
public class ModelController {

    private final RiskModelService riskModelService;
    private final AuditLogService auditLogService;

    /** 模型卡：训练状态、AUC/召回/混淆矩阵、ROC、特征重要度 */
    @GetMapping("/card")
    public Result<Map<String, Object>> card() {
        return Result.ok(riskModelService.card());
    }

    /** 触发一次离线训练并返回最新模型卡 */
    @PostMapping("/train")
    public Result<Map<String, Object>> train() {
        Map<String, Object> result = riskModelService.train();
        auditLogService.record("model.risk.train", "risk_model", null,
                "离线训练用药风险模型：" + result.get("message"), null);
        if (!Boolean.TRUE.equals(result.get("trained"))) {
            return Result.ok(result);
        }
        return Result.ok(riskModelService.card());
    }
}
