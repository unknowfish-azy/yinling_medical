package com.example.ylysh.service.sms;

/**
 * 短信发送通道抽象：业务层只关心"发没发出去"，不关心具体网关。
 * 目前提供华为云短信实现；未配置凭据时由 {@link SmsService} 回退为留痕模拟通道。
 */
public interface SmsSender {

    /**
     * @param phone   接收手机号，国内号码可带 +86
     * @param content 短信正文
     */
    SmsResult send(String phone, String content);

    /**
     * 发送结果。reason 用于前端提示与通知日志留痕。
     */
    record SmsResult(boolean success, String reason) {
    }
}
