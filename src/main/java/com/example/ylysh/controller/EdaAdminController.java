package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.eda.EdaDailyBudget;
import com.example.ylysh.eda.EdaEvaluationService;
import com.example.ylysh.eda.EdaEvolutionService;
import com.example.ylysh.eda.EdaRunConfig;
import com.example.ylysh.eda.EdaTaskService;
import com.example.ylysh.eda.EdaToolCatalog;
import com.example.ylysh.entity.EdaTask;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理端：任务运维、运行指标、工具清单、评测与进化审批。
 * <p>
 * 审批与回滚只在这里开放，且全部写审计——进化能生效，必须有人签字。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/eda")
@RequiredArgsConstructor
public class EdaAdminController {

    private final EdaTaskService taskService;
    private final EdaEvaluationService evaluationService;
    private final EdaEvolutionService evolutionService;
    private final EdaToolCatalog toolCatalog;
    private final EdaDailyBudget dailyBudget;

    @GetMapping("/tasks")
    public Result<List<Map<String, Object>>> tasks(@RequestParam(required = false) String status,
                                                    @RequestParam(defaultValue = "20") int limit) {
        List<Map<String, Object>> list = taskService.list(status, limit).stream()
                .map(EdaTaskController::summary)
                .toList();
        return Result.ok(list);
    }

    @GetMapping("/tasks/{taskNo}")
    public Result<Map<String, Object>> task(@PathVariable String taskNo) {
        EdaTask task = taskService.find(taskNo);
        return task == null ? Result.fail("任务不存在") : Result.ok(taskService.detail(task));
    }

    @PostMapping("/tasks/{taskNo}/retry")
    public Result<Map<String, Object>> retry(@PathVariable String taskNo) {
        EdaTask task = taskService.find(taskNo);
        if (task == null) {
            return Result.fail("任务不存在");
        }
        try {
            taskService.retry(task, "admin:" + UserContext.getUserId());
            return Result.ok(taskService.detail(taskService.find(taskNo)));
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 运行指标：任务分布 + 进化总览 + 工具版本清单 */
    @GetMapping("/metrics")
    public Result<Map<String, Object>> metrics() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tasks", taskService.stats());
        data.put("evolution", evolutionService.overview());
        data.put("dailyBudget", dailyBudget.snapshot());
        data.put("toolCount", toolCatalog.all().size());
        return Result.ok(data);
    }

    @GetMapping("/tools")
    public Result<List<Map<String, Object>>> tools() {
        return Result.ok(toolCatalog.describe());
    }

    /** 跑一次基线评测，结果落 eda_eval_run，作为后续候选的对照 */
    @PostMapping("/eval")
    public Result<Map<String, Object>> evaluateBaseline(@RequestParam(defaultValue = "rule") String mode) {
        try {
            EdaRunConfig config = new EdaRunConfig("admin-baseline", mode, "");
            return Result.ok(evaluationService.evaluate(config, null).metrics());
        } catch (Exception e) {
            log.error("基线评测失败", e);
            return Result.fail("评测失败：" + e.getMessage());
        }
    }

    @GetMapping("/candidates")
    public Result<List<Map<String, Object>>> candidates(@RequestParam(required = false) String kind) {
        return Result.ok(evolutionService.list(kind));
    }

    @PostMapping("/candidates")
    public Result<Map<String, Object>> createCandidate(@RequestBody CandidateRequest request) {
        try {
            var candidate = evolutionService.create(request.kind(), request.key(), request.payload(),
                    "admin:" + UserContext.getUserId());
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", candidate.getId());
            view.put("key", candidate.getCandidateKey());
            view.put("kind", candidate.getKind());
            view.put("status", candidate.getStatus());
            return Result.ok(view);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    @PostMapping("/candidates/{id}/evaluate")
    public Result<Map<String, Object>> evaluateCandidate(@PathVariable Long id) {
        try {
            return Result.ok(evolutionService.evaluate(id));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    @PostMapping("/candidates/{id}/approve")
    public Result<Map<String, Object>> approve(@PathVariable Long id,
                                               @RequestParam(required = false) Integer grayPercent) {
        try {
            return Result.ok(evolutionService.approve(id, "admin:" + UserContext.getUserId(), grayPercent));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    @GetMapping("/promotions")
    public Result<Object> promotions() {
        return Result.ok(evolutionService.promotions());
    }

    @PostMapping("/promotions/{id}/rollback")
    public Result<Map<String, Object>> rollback(@PathVariable Long id,
                                                @RequestBody(required = false) RollbackRequest request) {
        try {
            String reason = request == null ? null : request.reason();
            return Result.ok(evolutionService.rollback(id, reason, "admin:" + UserContext.getUserId()));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /**
     * 候选入参。payload 结构随 kind 变化：
     * PROMPT 支持 appendix / rewrites，ROUTER 支持 mode。
     */
    public record CandidateRequest(String kind, String key, Map<String, Object> payload) {
    }

    public record RollbackRequest(String reason) {
    }
}
