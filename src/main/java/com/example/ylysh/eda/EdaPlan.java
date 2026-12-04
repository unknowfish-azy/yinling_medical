package com.example.ylysh.eda;

import java.util.List;
import java.util.Map;

/**
 * 一次执行的计划快照。落库后即为回放依据，不允许执行过程中再改。
 *
 * @param mode    规划模式：rule / llm / skill_direct
 * @param version 规划器版本，与金标集版本一起决定指标是否可比
 * @param steps   有序步骤
 * @param note    规划当刻的说明，如"输入超出照护范围，未规划步骤"
 */
public record EdaPlan(String mode, String version, List<Step> steps, String note) {

    public EdaPlan {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    public boolean empty() {
        return steps.isEmpty();
    }

    /**
     * @param no   步骤序号，从 1 开始
     * @param tool 工具名
     * @param args 已清洗的参数（不含 elderId）
     * @param risk 风险等级
     */
    public record Step(int no, String tool, Map<String, Object> args, EdaRiskLevel risk) {

        public Step {
            args = args == null ? Map.of() : Map.copyOf(args);
        }
    }
}
