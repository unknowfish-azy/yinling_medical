package com.example.ylysh.service.ocr;

/**
 * 人工确认动作：一个字段一条。
 * <p>
 * {@code correctedValue} 为空表示接受 OCR 归一值；{@code reject=true} 表示该字段不可用，
 * 两者同时出现时以驳回为准。确认动作不可覆盖历史结论，已确认字段如需纠正应新建识别任务。
 */
public record OcrFieldDecision(
        String fieldKey,
        String correctedValue,
        Boolean reject,
        String remark) {

    public boolean rejected() {
        return Boolean.TRUE.equals(reject);
    }
}