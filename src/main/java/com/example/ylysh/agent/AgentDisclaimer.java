package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 答复末尾的免责声明。
 * <p>
 * 单个工具的输出必须自带声明——MCP 调用与单元测试都会单独读它，不能只靠编排层补。
 * 但多个工具拼成一段话时，每段都挂一遍声明会显得机械（"…（不替代医嘱）。（以上为档案记录…）"），
 * 所以编排层统一剥离，末尾只留一次。
 * <p>
 * 文案与 {@code DoseRules} 里的剂量提示、工具里的病历声明保持一致，改一处要同时改。
 */
public final class AgentDisclaimer {

    /** 病历类结论：给的是记录，不是诊断 */
    public static final String RECORD = "（以上为档案记录，不替代医嘱与诊断意见）";

    /** 剂量校验结论：给的是提示，不是处方 */
    public static final String DOSE = "（提示仅供参考，不替代医嘱）";

    private static final List<String> ALL = List.of(RECORD, DOSE);

    private AgentDisclaimer() {
    }

    /** 去掉句末声明，返回正文（可能是空串） */
    public static String strip(String text) {
        if (text == null) {
            return "";
        }
        String body = text;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String tail : ALL) {
                if (body.endsWith(tail)) {
                    body = body.substring(0, body.length() - tail.length());
                    changed = true;
                }
            }
        }
        return body.strip();
    }

    /** 按固定顺序收集文本里出现的声明，用于合并后统一追加 */
    public static List<String> collect(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (String tail : ALL) {
            if (text.contains(tail)) {
                found.add(tail);
            }
        }
        return new ArrayList<>(found);
    }
}
