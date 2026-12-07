package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;

/**
 * 转让主联系人请求。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FamilyTransferPrimaryRequest(
        @NotNull(message = "转让失败：仅主联系人可转让给生效中的成员") Long userId) {
}
