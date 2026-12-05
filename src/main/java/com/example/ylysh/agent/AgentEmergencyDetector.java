package com.example.ylysh.agent;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 紧急词直连：摔倒、胸痛、喘不上气这类描述不能等大模型慢慢判断，
 * 在进入意图规划之前就识别并触发 SOS。
 * <p>
 * 只做保守匹配：出现「预防 / 怎么防 / 风险 / 如果有」等假设或科普语境时不触发，
 * 避免回答「怎么预防摔倒」时反而创建一条呼救。
 */
public final class AgentEmergencyDetector {

    private static final Map<String, String> KEYWORDS = new LinkedHashMap<>();

    static {
        KEYWORDS.put("摔倒", "摔倒/起不来");
        KEYWORDS.put("跌倒", "摔倒/起不来");
        KEYWORDS.put("起不来", "摔倒/起不来");
        KEYWORDS.put("胸痛", "胸痛/胸闷");
        KEYWORDS.put("胸闷", "胸痛/胸闷");
        KEYWORDS.put("心梗", "胸痛/胸闷");
        KEYWORDS.put("喘不上气", "呼吸困难");
        KEYWORDS.put("呼吸困难", "呼吸困难");
        KEYWORDS.put("低血糖", "低血糖");
        KEYWORDS.put("昏迷", "意识不清");
        KEYWORDS.put("晕倒", "意识不清");
        KEYWORDS.put("叫不醒", "意识不清");
        KEYWORDS.put("大出血", "出血");
        KEYWORDS.put("流血不止", "出血");
        KEYWORDS.put("自杀", "自伤风险");
        KEYWORDS.put("不想活", "自伤风险");
    }

    private static final String[] HARMLESS_CONTEXT = {
            "预防", "怎么防", "如何防", "风险", "会不会", "如果", "万一", "科普", "注意"
    };

    private AgentEmergencyDetector() {
    }

    /**
     * @return 命中时返回紧急原因，未命中返回 null
     */
    public static String detect(String message) {
        if (message == null || message.isBlank()) {
            return null;
        }
        String text = message.replaceAll("\\s+", "");
        for (Map.Entry<String, String> entry : KEYWORDS.entrySet()) {
            int index = text.indexOf(entry.getKey());
            if (index < 0) {
                continue;
            }
            // 明确否定：「没有摔倒」「没摔倒」「不会摔倒」
            String before = text.substring(Math.max(0, index - 3), index);
            if (before.contains("没有") || before.endsWith("没") || before.contains("不会")
                    || before.contains("不曾")) {
                continue;
            }
            if (isEducational(text)) {
                continue;
            }
            return entry.getValue();
        }
        return null;
    }

    private static boolean isEducational(String text) {
        for (String word : HARMLESS_CONTEXT) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }
}
