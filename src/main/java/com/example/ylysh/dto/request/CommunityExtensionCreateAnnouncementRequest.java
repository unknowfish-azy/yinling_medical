package com.example.ylysh.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;

/**
 * 发布社区公告/健康宣教请求体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommunityExtensionCreateAnnouncementRequest(
        @NotBlank(message = "请填写标题和内容") String title,
        @NotBlank(message = "请填写标题和内容") String content,
        String category,
        String tags
) {
}
