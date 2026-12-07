package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 老人撤销本次确认请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record VoiceUndoRequest(
        Long voiceRecordId) {
}
