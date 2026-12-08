package com.example.ylysh.service.feishu;

import com.example.ylysh.config.FeishuAcceptanceProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 飞书自定义机器人验收通知发送器。
 * <p>
 * 安全：配置 secret 时按飞书「签名校验」规则计算 sign = Base64(HmacSHA256(timestamp + "\n" + secret))。
 * 重试：最多 3 次（含首次），失败逐级退避；3 次仍失败记录 error 日志并返回失败结果。
 * 幂等：同一消息可安全重发，由调用方按通知记录控制频次。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FeishuAcceptanceSender {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_ATTEMPTS = 3;

    private final FeishuAcceptanceProperties properties;
    private final RestClient.Builder restClientBuilder;

    private RestClient restClient;

    private RestClient client() {
        if (restClient == null) {
            restClient = restClientBuilder.build();
        }
        return restClient;
    }

    /**
     * 发送验收通知，失败最多重试 {@value #MAX_ATTEMPTS} 次。
     */
    public SendResult send(FeishuAcceptanceMessage message) {
        if (!properties.isEnabled()) {
            log.info("飞书验收通知未启用，仅记录：item={} event={}", message.itemName(), message.eventType());
            return SendResult.skipped("feishu disabled");
        }
        if (properties.getWebhook() == null || properties.getWebhook().isBlank()) {
            log.error("飞书验收通知 webhook 未配置：item={}", message.itemName());
            return SendResult.failed("webhook 未配置", 0);
        }
        Map<String, Object> payload = buildPayload(message);
        int attempts = Math.min(Math.max(1, properties.getMaxAttempts()), MAX_ATTEMPTS);
        String lastError = "";
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                client().post()
                        .uri(properties.getWebhook())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .toBodilessEntity();
                // 飞书返回 2xx 即视为送达；非 2xx 由 retrieve 抛异常进入重试
                log.info("飞书验收通知已发送：item={} event={} attempt={}",
                        message.itemName(), message.eventType(), attempt);
                return SendResult.sent(attempt);
            } catch (Exception exception) {
                lastError = exception.getClass().getSimpleName() + ": " + exception.getMessage();
                log.warn("飞书验收通知发送失败（第 {}/{} 次）：item={} error={}",
                        attempt, attempts, message.itemName(), lastError);
                if (attempt < attempts) {
                    sleepQuietly(attempt);
                }
            }
        }
        log.error("飞书验收通知发送失败已达最大重试次数 {}：item={} error={}",
                attempts, message.itemName(), lastError);
        return SendResult.failed(lastError, attempts);
    }

    private void sleepQuietly(int attempt) {
        try {
            Thread.sleep(500L * attempt);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private Map<String, Object> buildPayload(FeishuAcceptanceMessage message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("msg_type", "text");
        payload.put("content", Map.of("text", buildText(message)));
        String secret = properties.getSecret();
        if (secret != null && !secret.isBlank()) {
            long timestamp = System.currentTimeMillis() / 1000;
            payload.put("timestamp", String.valueOf(timestamp));
            payload.put("sign", sign(secret, timestamp));
        }
        return payload;
    }

    /**
     * 签名：Base64(HmacSHA256(timestamp + "\n" + secret))。
     */
    public String sign(String secret, long timestamp) {
        try {
            String stringToSign = timestamp + "\n" + secret;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(raw);
        } catch (Exception exception) {
            throw new IllegalStateException("飞书签名计算失败", exception);
        }
    }

    /**
     * 通知模板：保留验收所需完整字段，并按事件类型给出标题。
     */
    public String buildText(FeishuAcceptanceMessage message) {
        String title = switch (message.eventType() == null ? "" : message.eventType()) {
            case "CREATED" -> "【新待验收任务】";
            case "STATUS_CHANGED" -> "【验收状态变更】";
            case "OVERDUE" -> "【验收逾期提醒】";
            default -> "【验收通知】";
        };
        StringBuilder builder = new StringBuilder();
        builder.append(title).append(message.itemName()).append('\n');
        builder.append("待验收项：").append(nullToEmpty(message.itemName())).append('\n');
        builder.append("提交人：").append(nullToEmpty(message.submitter())).append('\n');
        builder.append("提交时间：").append(message.submitTime() == null ? "-" : message.submitTime().format(TIME_FORMAT)).append('\n');
        builder.append("验收入口：").append(nullToEmpty(message.entryUrl())).append('\n');
        builder.append("附件说明：").append(nullToEmpty(message.attachments())).append('\n');
        builder.append("当前状态：").append(nullToEmpty(message.status())).append('\n');
        builder.append("截止时间：").append(message.dueAt() == null ? "-" : message.dueAt().format(TIME_FORMAT)).append('\n');
        builder.append("请验收负责人及时审核。");
        return builder.toString();
    }

    private String nullToEmpty(String value) {
        return value == null ? "-" : value;
    }

    /** 发送结果。 */
    public record SendResult(boolean success, int attempts, String error, boolean skipped) {
        public static SendResult sent(int attempts) {
            return new SendResult(true, attempts, null, false);
        }

        public static SendResult failed(String error, int attempts) {
            return new SendResult(false, attempts, error, false);
        }

        public static SendResult skipped(String error) {
            return new SendResult(true, 0, error, true);
        }
    }
}
