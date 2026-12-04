package com.example.ylysh.service.sms;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 华为云短信（MSGSMS）发送实现。
 * <p>
 * 使用 AppKey/AppSecret 计算 WSSE PasswordDigest，调用批量发送接口；
 * 凭据未配置时 {@link #configured()} 返回 false，由 {@link SmsService} 回退模拟通道，
 * 保证本地演示不因缺少云资源而中断。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HuaweiSmsSender implements SmsSender {

    private static final DateTimeFormatter CREATED_FORMATTER = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
            .withZone(ZoneOffset.UTC);

    private final ObjectMapper objectMapper;

    private final RestClient restClient = buildClient();

    @Value("${huawei.sms.enabled:false}")
    private boolean enabled;

    @Value("${huawei.sms.endpoint:https://smsapi.cn-north-4.myhuaweicloud.com}")
    private String endpoint;

    @Value("${huawei.sms.app-key:}")
    private String appKey;

    @Value("${huawei.sms.app-secret:}")
    private String appSecret;

    @Value("${huawei.sms.sign-name:}")
    private String signName;

    @Value("${huawei.sms.template-id:}")
    private String templateId;

    /** 是否具备真实下发条件：开关打开且关键凭据齐全 */
    public boolean configured() {
        return enabled && StringUtils.hasText(appKey) && StringUtils.hasText(appSecret)
                && StringUtils.hasText(signName) && StringUtils.hasText(templateId);
    }

    @Override
    public SmsResult send(String phone, String content) {
        if (!configured()) {
            return new SmsResult(false, "华为云短信未配置（缺少 AK/SK、签名或模板 ID）");
        }
        try {
            Map<String, String> form = new LinkedHashMap<>();
            form.put("to", normalizePhone(phone));
            form.put("templateId", templateId);
            form.put("signature", signName);
            // 模板变量：约定模板正文为「${1}」，业务内容整体作为第 1 个变量
            form.put("templateParas", objectMapper.writeValueAsString(new String[]{content}));

            String body = restClient.post()
                    .uri(endpoint + "/sms/batchSendSms/v1")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .header("Authorization", "WSSE realm=\"SDP\",profile=\"UsernameToken\",type=\"Appkey\"")
                    .header("X-WSSE", wsse())
                    .body(toFormBody(form))
                    .retrieve()
                    .body(String.class);

            JsonNode node = objectMapper.readTree(body == null ? "{}" : body);
            String code = node.path("code").asText("");
            if ("000000".equals(code)) {
                return new SmsResult(true, "华为云短信已提交");
            }
            return new SmsResult(false, "华为云短信返回 code=" + code + "，"
                    + node.path("description").asText(""));
        } catch (Exception e) {
            log.warn("华为云短信发送失败 phone={}: {}", maskPhone(phone), e.getMessage());
            return new SmsResult(false, "华为云短信调用失败：" + e.getMessage());
        }
    }

    /** WSSE UsernameToken：PasswordDigest = Base64(SHA256(Nonce + Created + AppSecret)) */
    private String wsse() throws Exception {
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String created = CREATED_FORMATTER.format(Instant.now());
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hashed = digest.digest((nonce + created + appSecret).getBytes(StandardCharsets.UTF_8));
        String passwordDigest = Base64.getEncoder().encodeToString(hashed);
        return "UsernameToken Username=\"" + appKey + "\",PasswordDigest=\"" + passwordDigest
                + "\",Nonce=\"" + nonce + "\",Created=\"" + created + "\"";
    }

    private String toFormBody(Map<String, String> form) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (builder.length() > 0) {
                builder.append('&');
            }
            builder.append(encode(entry.getKey())).append('=').append(encode(entry.getValue()));
        }
        return builder.toString();
    }

    private String encode(String value) {
        return java.net.URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    /** 国内号码统一补 +86，避免网关按国际号码计费或拒绝 */
    private String normalizePhone(String phone) {
        String trimmed = phone == null ? "" : phone.trim();
        if (trimmed.startsWith("+")) {
            return trimmed;
        }
        return "+86" + trimmed;
    }

    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private static RestClient buildClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        return RestClient.builder().requestFactory(factory).build();
    }
}
