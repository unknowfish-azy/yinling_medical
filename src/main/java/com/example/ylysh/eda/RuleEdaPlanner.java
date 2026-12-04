package com.example.ylysh.eda;

import com.example.ylysh.agent.AgentIntentPlanner;
import com.example.ylysh.agent.AgentTimeParser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 规则规划器：完全离线、可解释，是"大模型不可用时的兜底"，也是评测的基线。
 * <p>
 * 只做三件事：复用既有意图规划器选工具、按工具声明的参数补上下文、按风险等级标注。
 */
@Component
@RequiredArgsConstructor
public class RuleEdaPlanner implements EdaPlanner {

    /** 与 AgentIntentPlanner 的版本保持一致，便于指标对齐 */
    public static final String VERSION = AgentIntentPlanner.VERSION;

    private final EdaToolCatalog catalog;

    @Override
    public EdaPlan plan(String question, EdaBudget budget, EdaRunConfig config) {
        if (question == null || question.isBlank()) {
            throw new EdaPlanException(EdaErrorCode.INVALID_INPUT, "问题不能为空");
        }
        // 候选版本可以带来口语词归一化表，替换后再做意图匹配；基线配置下这里是空操作
        String normalized = config == null ? question : config.rewrite(question);
        if (AgentIntentPlanner.negatedLookup(normalized)) {
            return new EdaPlan("rule", VERSION, List.of(), "用户明确表示不需要查询");
        }
        if (AgentIntentPlanner.outOfScope(normalized)) {
            return new EdaPlan("rule", VERSION, List.of(), "输入超出用药照护范围，未规划工具");
        }

        List<String> names = AgentIntentPlanner.tools(normalized);
        Integer days = AgentTimeParser.days(normalized);
        String date = AgentTimeParser.date(normalized);

        List<EdaPlan.Step> steps = new ArrayList<>();
        int no = 1;
        for (String name : names) {
            if (no > budget.remainingSteps()) {
                break;
            }
            EdaToolSpec spec = catalog.find(name).orElse(null);
            if (spec == null) {
                // 意图表里可能有尚未注册的工具，落不到执行层就当没规划过
                continue;
            }
            Map<String, Object> args = new LinkedHashMap<>();
            if (days != null && spec.parameters().containsKey("days")) {
                args.put("days", days);
            }
            if (date != null && spec.parameters().containsKey("date")) {
                args.put("date", date);
            }
            if (spec.parameters().containsKey("query")) {
                args.put("query", question);
            }
            steps.add(new EdaPlan.Step(no++, spec.name(), catalog.sanitize(spec, args), spec.risk()));
        }
        String note = steps.isEmpty() ? "未匹配到可用工具，按规则不执行" : "规则规划";
        return new EdaPlan("rule", VERSION, steps, note);
    }
}
