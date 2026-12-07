package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;

/**
 * 社区手工建单请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityCreateRequest(
        Long elderId,
        @NotBlank(message = "请填写工单标题") String title,
        String source,
        String content,
        String riskLevel
) {
}
