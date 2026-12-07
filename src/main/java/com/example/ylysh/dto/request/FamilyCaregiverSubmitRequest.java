package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 照护者负担评估提交请求。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyCaregiverSubmitRequest(
        Long elderId,
        @NotNull(message = "请完整回答 12 道题，每题 0–4 分")
        @Size(min = 12, max = 12, message = "请完整回答 12 道题，每题 0–4 分")
        List<Integer> answers) {
}
