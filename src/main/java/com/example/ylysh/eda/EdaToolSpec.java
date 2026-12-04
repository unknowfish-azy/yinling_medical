package com.example.ylysh.eda;

import com.example.ylysh.agent.AgentTool;

import java.util.Map;

/**
 * 工具的运行期描述：在 {@link AgentTool} 之上补齐版本、风险等级与超时。
 * <p>
 * 版本是"这次结果由哪版工具产生"的凭证，演进工具时必须升版本，否则历史步骤无法解释。
 *
 * @param tool      原始工具定义，执行时直接复用，避免两套实现
 * @param version   工具版本
 * @param risk      风险等级
 * @param timeoutMs 单步超时
 */
public record EdaToolSpec(AgentTool tool, String version, EdaRiskLevel risk, int timeoutMs) {

    public String name() {
        return tool.name();
    }

    public String title() {
        return tool.title();
    }

    public boolean mutating() {
        return tool.mutating();
    }

    public Map<String, Object> parameters() {
        return tool.parameters();
    }
}
