package com.example.ylysh.service;

import com.huaweicloud.sdk.core.auth.BasicCredentials;
import com.huaweicloud.sdk.moderation.v3.ModerationClient;
import com.huaweicloud.sdk.moderation.v3.model.RunTextModerationRequest;
import com.huaweicloud.sdk.moderation.v3.model.RunTextModerationResponse;
import com.huaweicloud.sdk.moderation.v3.model.TextDetectionDataReq;
import com.huaweicloud.sdk.moderation.v3.model.TextDetectionReq;
import com.huaweicloud.sdk.moderation.v3.model.TextDetectionResult;
import com.huaweicloud.sdk.moderation.v3.region.ModerationRegion;
import com.example.ylysh.config.HuaweiCloudProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 华为云内容审核（Moderation）封装：对 ASR 识别出的文本做安全审核。
 */
@Slf4j
@Service
public class ModerationService {

    /** 审核结论：0-通过 */
    public static final int PASS = 0;
    /** 审核结论：1-疑似 */
    public static final int REVIEW = 1;
    /** 审核结论：2-违规 */
    public static final int BLOCK = 2;
    /** 审核结论：3-审核失败（接口异常，不代表内容违规） */
    public static final int FAILED = 3;

    /** 需要审核的类目：涉政、辱骂、色情、广告、违禁、灌水、自定义黑名单 */
    private static final List<String> CATEGORIES =
            List.of("politics", "abuse", "porn", "ad", "contraband", "flood", "ban");

    private final String ak;
    private final String sk;
    private final String projectId;
    private final String region;
    private final String securityToken;

    /** 懒加载：凭证未配置或错误时不阻断应用启动 */
    private volatile ModerationClient moderationClient;

    public ModerationService(HuaweiCloudProperties properties) {
        this.ak = properties.getAk();
        this.sk = properties.getSk();
        this.projectId = properties.getProjectId();
        this.region = properties.getRegion();
        this.securityToken = properties.getSecurityToken();
    }

    /** 测试用：直接给定凭据，等价于对应配置（仅收敛，不热更） */
    ModerationService(String ak, String sk, String projectId, String region, String securityToken) {
        this(propertiesOf(ak, sk, projectId, region, securityToken));
    }

    private static HuaweiCloudProperties propertiesOf(String ak, String sk, String projectId,
                                                      String region, String securityToken) {
        HuaweiCloudProperties properties = new HuaweiCloudProperties();
        properties.setAk(ak);
        properties.setSk(sk);
        properties.setProjectId(projectId);
        properties.setRegion(region);
        properties.setSecurityToken(securityToken);
        return properties;
    }

    private ModerationClient client() {
        if (moderationClient == null) {
            synchronized (this) {
                if (moderationClient == null) {
                    BasicCredentials credentials = new BasicCredentials()
                            .withAk(ak)
                            .withSk(sk)
                            .withProjectId(projectId);
                    if (securityToken != null && !securityToken.isBlank()) {
                        credentials.withSecurityToken(securityToken);
                    }
                    moderationClient = ModerationClient.newBuilder()
                            .withCredential(credentials)
                            .withRegion(ModerationRegion.valueOf(region))
                            .build();
                }
            }
        }
        return moderationClient;
    }

    /**
     * 文本审核。接口异常时返回 {@link #FAILED}，不抛异常，避免因审核服务不可用而阻断业务。
     */
    public ModerationResult checkText(String text) {
        if (text == null || text.isBlank()) {
            return new ModerationResult(PASS, "normal", "pass", null);
        }
        try {
            TextDetectionReq body = new TextDetectionReq()
                    .withCategories(CATEGORIES)
                    .withData(new TextDetectionDataReq()
                            .withText(text)
                            .withLanguage(TextDetectionDataReq.LanguageEnum.ZH));
            RunTextModerationResponse response =
                    client().runTextModeration(new RunTextModerationRequest().withBody(body));

            TextDetectionResult result = response.getResult();
            if (result == null) {
                log.warn("内容审核返回结果为空，requestId={}", response.getRequestId());
                return new ModerationResult(FAILED, null, null, "审核结果为空");
            }

            String suggestion = result.getSuggestion();
            int code;
            if ("pass".equalsIgnoreCase(suggestion)) {
                code = PASS;
            } else if ("review".equalsIgnoreCase(suggestion)) {
                code = REVIEW;
            } else if ("block".equalsIgnoreCase(suggestion)) {
                code = BLOCK;
            } else {
                code = FAILED;
            }
            log.info("内容审核完成，suggestion={}，label={}，code={}", suggestion, result.getLabel(), code);
            return new ModerationResult(code, result.getLabel(), suggestion, null);
        } catch (Exception e) {
            log.error("内容审核调用失败，text={}", text, e);
            return new ModerationResult(FAILED, null, null, e.getMessage());
        }
    }

    /**
     * 审核结论。
     *
     * @param code       0-通过，1-疑似，2-违规，3-审核失败
     * @param label      命中标签
     * @param suggestion 接口原始建议 pass/review/block
     * @param detail     失败原因
     */
    public record ModerationResult(int code, String label, String suggestion, String detail) {

        public boolean blocked() {
            return code == BLOCK;
        }
    }
}
