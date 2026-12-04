package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 转人工出口：智能体答不上来或情况紧急时，给社区与家属各留一个按钮。
 * <p>
 * 按钮带出去的是<b>一句待发送的话</b>，不是已执行的动作：
 * 用户点一下等于把这句再问一遍，仍然走 workorder.create / family.notify
 * 原有的二次确认与审计链路。接口层直接建单会绕过确认，也会让「误点一下」变成真实派单。
 */
public final class AgentEscalation {

    /** 原话摘要上限：转单描述不需要整段对话 */
    private static final int BRIEF_MAX_LENGTH = 60;

    private AgentEscalation() {
    }

    /**
     * @param question 用户原问题
     * @param urgent   紧急场景（呼救）：原因文案更直接，提醒同时联系社区与家属
     * @return 可直接放进响应体的结构：reason + actions[{tool,label,message}]
     */
    public static Map<String, Object> of(String question, boolean urgent) {
        String brief = brief(question);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reason", urgent
                ? "情况紧急，建议同时联系社区与家属，别等智能体继续查"
                : "这个问题超出我的知识范围，转人工跟进更稳妥");
        List<Map<String, Object>> actions = new ArrayList<>();
        actions.add(action("workorder.create", "转社区跟进",
                "把这个情况转给社区跟进：" + brief));
        actions.add(action("family.notify", "联系家属",
                "帮我通知家属，有件事需要一起商量：" + brief));
        data.put("actions", actions);
        return data;
    }

    private static Map<String, Object> action(String tool, String label, String message) {
        Map<String, Object> action = new LinkedHashMap<>();
        action.put("tool", tool);
        action.put("label", label);
        action.put("message", message);
        return action;
    }

    /** 去掉多余空白并截断，避免把一整段会话塞进工单描述 */
    static String brief(String question) {
        String text = question == null ? "" : question.replaceAll("\\s+", " ").trim();
        if (text.isEmpty()) {
            return "老人近期情况需要人工跟进";
        }
        return text.length() > BRIEF_MAX_LENGTH
                ? text.substring(0, BRIEF_MAX_LENGTH) + "…"
                : text;
    }
}
