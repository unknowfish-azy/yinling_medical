package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 社区端病例核验请求体：结论只能是 verified / returned，退回时备注必填。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MedicalCaseCommunityReviewRequest(
        @NotBlank(message = "核验结论只能是 verified 或 returned")
        @Pattern(regexp = "verified|returned", message = "核验结论只能是 verified 或 returned")
        String decision,
        String note) {
}
