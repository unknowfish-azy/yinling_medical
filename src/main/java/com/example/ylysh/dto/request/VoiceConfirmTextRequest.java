package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 语音指令文本确认请求体：记录ID + 识别文本 + 可选幂等键。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record VoiceConfirmTextRequest(
        @NotNull(message = "缺少语音识别内容，请再说一次「我吃药了」") Long voiceRecordId,
        @NotBlank(message = "缺少语音识别内容，请再说一次「我吃药了」") String text,
        String idempotencyKey) {
}
