package com.example.ylysh.eda;

import com.example.ylysh.service.LlmClientService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 规划路由：按生效配置在规则与大模型之间选择，任何异常都收敛到规则。
 * <p>
 * 这是"降级不中断主流程"的落点——大模型超时、返回非法 JSON、未配置，
 * 都只是少了一次模型调用，不会让任务失败。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EdaPlannerRouter {

    private final RuleEdaPlanner rulePlanner;
    private final LlmEdaPlanner llmPlanner;
    private final LlmClientService llmClient;

    public EdaPlan plan(String question, EdaBudget budget, EdaRunConfig config) {
        boolean wantLlm = config != null && "llm".equalsIgnoreCase(config.plannerMode())
                && llmClient.isAvailable();
        if (!wantLlm) {
            return rulePlanner.plan(question, budget, config);
        }
        try {
            EdaPlan planned = llmPlanner.plan(question, budget, config);
            if (!planned.empty()) {
                return planned;
            }
            // 模型判断"无需调用工具"时，用规则再确认一次，避免把可回答的问题答成空
            EdaPlan fallback = rulePlanner.plan(question, budget, config);
            return fallback.empty() ? planned : fallback;
        } catch (EdaBudget.Exceeded e) {
            throw e;
        } catch (Exception e) {
            log.warn("大模型规划失败，回退规则规划：{}", e.getMessage());
            return rulePlanner.plan(question, budget, config);
        }
    }
}
