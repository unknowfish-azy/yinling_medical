package com.example.ylysh.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 验收通知飞书渠道配置。
 * <p>
 * webhook 为飞书自定义机器人地址；secret 用于签名校验（安全设置「签名校验」），
 * 未配置时按飞书规则不携带 sign。enabled=false 时仅落库不实际发送，便于灰度。
 */
@Data
@Component
@ConfigurationProperties(prefix = "ylysh.acceptance.feishu")
public class FeishuAcceptanceProperties {

    /** 飞书自定义机器人 Webhook 地址 */
    private String webhook = "";

    /** 签名密钥（飞书机器人「签名校验」） */
    private String secret = "";

    /** 是否实际发送；false 时只记录日志与落库 */
    private boolean enabled = false;

    /** 验收入口基础地址，拼接任务ID生成链接 */
    private String entryBaseUrl = "http://localhost:8080/acceptance/";

    /** 发送失败最大重试次数（含首次，不超过 3） */
    private int maxAttempts = 3;
}
