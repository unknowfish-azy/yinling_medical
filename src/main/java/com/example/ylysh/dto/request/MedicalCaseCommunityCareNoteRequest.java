package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;

/**
 * 社区护理参考意见请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MedicalCaseCommunityCareNoteRequest(
        @NotBlank(message = "请填写护理参考意见") String note) {
}
