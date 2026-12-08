package com.example.ylysh.ml.reminder;

import java.time.LocalDateTime;

/**
 * 一条提醒响应评测样本。
 * <p>
 * 标签语义严格分离：
 * <ul>
 *   <li>{@code label=1}：时间窗口内确认为<b>未响应提醒</b>；</li>
 *   <li>{@code label=0}：时间窗口内已响应；</li>
 *   <li>待确认 / 疑似漏服 / 严重漏服<b>不进入</b>本样本集，避免把"未知"当成"已响应"。</li>
 * </ul>
 * 标签来源四级：{@code system}（系统记录）/ {@code user}（用户报告）/
 * {@code family}（家属核实）/ {@code professional}（专业人员核实）。
 *
 * @param id         样本唯一标识
 * @param elderId    老人ID
 * @param time       提醒时间点
 * @param label      1-未响应，0-已响应
 * @param labelSource 标签来源（四级之一）
 * @param context    该时间点的上下文特征
 */
public record ReminderSample(String id, Long elderId, LocalDateTime time,
                             int label, String labelSource, ReminderContext context) {

    public static final String SOURCE_SYSTEM = "system";
    public static final String SOURCE_USER = "user";
    public static final String SOURCE_FAMILY = "family";
    public static final String SOURCE_PROFESSIONAL = "professional";

    public static final java.util.Set<String> SOURCES = java.util.Set.of(
            SOURCE_SYSTEM, SOURCE_USER, SOURCE_FAMILY, SOURCE_PROFESSIONAL);

    public ReminderSample {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("样本 id 不能为空");
        }
        if (label != 0 && label != 1) {
            throw new IllegalArgumentException("label 只能是 0 或 1：" + label);
        }
        if (!SOURCES.contains(labelSource)) {
            throw new IllegalArgumentException("非法标签来源：" + labelSource);
        }
        if (context == null) {
            throw new IllegalArgumentException("context 不能为空");
        }
    }

    public boolean positive() {
        return label == 1;
    }
}
