package com.example.ylysh.service;

import com.example.ylysh.agent.AgentGoldenSet;
import com.example.ylysh.agent.AgentIntentPlanner;
import com.example.ylysh.agent.AgentTaskSet;
import com.example.ylysh.agent.AgentTool;
import com.example.ylysh.agent.AgentToolRegistry;
import com.example.ylysh.agent.AgentToolSelector;
import com.example.ylysh.agent.FactConsistencySet;
import com.example.ylysh.agent.HallucinationSet;
import com.example.ylysh.config.CareThresholds;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能体评测汇总：把「离线工具选择回归」和「真实用户反馈统计」放在同一张报告里。
 * <p>
 * 与风险模型评测（ModelEvaluationService）分开：这里评的是智能体有没有选对工具、
 * 有没有误触发写操作、回答里的数字有没有依据、用户是否满意，不评价疾病风险预测效果。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentEvaluationService {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AgentFeedbackService feedbackService;
    private final AgentToolRegistry toolRegistry;
    private final LlmClientService llmClient;
    private final AgentTrajectoryService trajectoryService;
    private final CareThresholds careThresholds;

    /** 全量口径：管理的离线复盘用，包含所有账号的差评样本 */
    public Map<String, Object> evaluate(int days) {
        return evaluate(days, null);
    }

    /**
     * @param badCaseOwner 差评样本的数据范围：非空只取该账号自己的（家属端请求必须传），
     *                     null 表示全量（管理员与离线评测）
     */
    public Map<String, Object> evaluate(int days, Long badCaseOwner) {
        int window = Math.min(Math.max(days, 1), 90);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMATTER));
        data.put("windowDays", window);
        data.put("toolSelection", AgentGoldenSet.evaluate());
        // 任务级口径：一句真实需求能不能拆出办成事所需的工具，而不只是单个工具命中
        data.put("taskCompletion", AgentTaskSet.evaluate());
        // 离线事实一致性：同一份标注集既跑回归也出指标，避免"文档口径"和"回归口径"分叉
        data.put("factConsistency", FactConsistencySet.evaluate());
        // 幻觉/答非所问标注集：知识类答复有没有引用命中条目、无命中时有没有硬答
        data.put("hallucinationGuard", HallucinationSet.evaluate());
        data.put("feedback", feedbackService.stats(window));
        data.put("groundedness", feedbackService.groundedness(window));
        data.put("badCases", feedbackService.badCases(10, badCaseOwner));

        int tools = 0;
        int mutating = 0;
        for (AgentTool tool : toolRegistry.all()) {
            tools++;
            if (tool.mutating()) {
                mutating++;
            }
        }
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("registeredTools", tools);
        runtime.put("mutatingTools", mutating);
        runtime.put("llmConfigured", llmClient.isAvailable());
        runtime.put("llmProvider", llmClient.providerLabel());
        runtime.put("toolContractEndpoint", "GET /api/agent/mcp/tools");
        data.put("runtime", runtime);
        // 工具候选裁剪：按标注集复算「实际下发给模型的工具数」，证明收窄后意图工具没被裁掉
        data.put("toolExposure", toolExposure(new ArrayList<>(toolRegistry.all())));

        Map<String, Object> loop = new LinkedHashMap<>();
        loop.put("signal", "用户赞/踩、护士满意度、社区工单结局、干预前后依从率");
        loop.put("sink", "agent_feedback 落库 + 工具轨迹留存");
        loop.put("action", "差评样本进入 badCases，人工确认后补入 evaluation/agent-golden-set.json，"
                + "由 AgentGoldenSetTest 锁定为回归用例；意图关键词或提示词改动必须重跑本评测");
        data.put("feedbackLoop", loop);
        // 轨迹指标：规则通道的回归在 toolSelection 里，模型通道的表现看这里，
        // 否则改完提示词只能等线上赞踩，两个通道的质量无法放在一起比
        data.put("trajectory", trajectoryService.report(window, badCaseOwner));
        data.put("scope", "离线规则通道回归 + 用户反馈统计 + 规则级事实一致性评分 + 线上轨迹形式指标；"
                + "不是大模型端到端能力评测，不是临床验证。"
                + "groundedness 为生成时的字符串匹配近似，factConsistency 为标注集上"
                + "「数字能否挂到正确指标」的规则评分，hallucinationGuard 为知识类答复"
                + "「是否引用命中条目、无命中是否拒答」的规则评分，三者都不判断医学正确性；"
                + "trajectory 的三项（漏查率、越界断言、超长率）也不判断医学正确性");
        return data;
    }

    /**
     * 工具候选裁剪效果：用 golden set 的真实问法复算一次下发数量。
     * <p>
     * {@code droppedRequiredTools > 0} 说明新工具或新规则让裁剪把本地意图工具裁掉了，
     * 属于回归，必须在发版前修复；{@code averageExposed} 则用于证明提示词确实变短了。
     */
    private Map<String, Object> toolExposure(List<AgentTool> tools) {
        int limit = careThresholds == null
                ? AgentToolSelector.DEFAULT_LIMIT : careThresholds.getMaxToolsPerCall();
        int sampled = 0;
        long exposedTotal = 0;
        int trimmed = 0;
        int droppedRequired = 0;
        for (AgentGoldenSet.Case item : AgentGoldenSet.load()) {
            if (item.refuse) {
                continue;
            }
            String question = item.question;
            if ((question == null || question.isBlank()) && !item.turns.isEmpty()) {
                question = item.turns.get(0).question;
            }
            if (question == null || question.isBlank()) {
                continue;
            }
            List<String> planned = AgentIntentPlanner.tools(question);
            List<String> selected = AgentToolSelector.select(question, tools, planned, limit);
            sampled++;
            exposedTotal += selected.size();
            if (selected.size() < tools.size()) {
                trimmed++;
            }
            if (!selected.containsAll(planned)) {
                droppedRequired++;
            }
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("registeredTools", tools.size());
        report.put("maxToolsPerCall", limit);
        report.put("sampledQuestions", sampled);
        report.put("averageExposed", sampled == 0 ? 0.0
                : Math.round(exposedTotal * 10.0 / sampled) / 10.0);
        report.put("trimmedRate", sampled == 0 ? 0.0
                : Math.round(trimmed * 1000.0 / sampled) / 10.0);
        report.put("droppedRequiredTools", droppedRequired);
        return report;
    }
}
