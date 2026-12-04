package com.example.ylysh.eda;

/**
 * 工具风险等级。等级决定要不要人工确认，而不是由工具自己声明"我安全"。
 */
public enum EdaRiskLevel {

    /** 只读、无副作用 */
    LOW,
    /** 读取临床或证据数据，泄露成本高，需审计 */
    MEDIUM,
    /** 有写入或对外通知，必须人工确认 */
    HIGH;

    public boolean requiresConfirmation() {
        return this == HIGH;
    }

    public static EdaRiskLevel parse(String value) {
        if (value == null || value.isBlank()) {
            return LOW;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return HIGH;
        }
    }
}
