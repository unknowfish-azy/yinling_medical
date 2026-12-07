package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

/**
 * 工单转派请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityTransferRequest(
        @NotNull(message = "请选择转派对象") Long targetUserId
) {
}
