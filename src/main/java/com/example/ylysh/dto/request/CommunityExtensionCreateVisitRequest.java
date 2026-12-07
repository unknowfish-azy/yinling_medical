package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;

/**
 * 手工创建上门走访任务请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityExtensionCreateVisitRequest(
        Long elderId,
        @NotBlank(message = "请填写走访任务标题") String title,
        String scheduledDate,
        Long assigneeId,
        String source,
        Long orderId,
        String serviceItems,
        String timeSlot
) {
}
