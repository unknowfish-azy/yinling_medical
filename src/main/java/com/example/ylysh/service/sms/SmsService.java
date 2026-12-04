package com.example.ylysh.service.sms;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 短信发送统一入口。
 * <p>
 * 配置华为云短信凭据时走真实网关；未配置时保留原有的留痕模拟通道，
 * 既能在演示现场看到完整通知链路，也不会伪造"已真实送达"。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SmsService {

    private final HuaweiSmsSender huaweiSmsSender;

    public SmsSender.SmsResult send(String phone, String content) {
        if (!StringUtils.hasText(phone)) {
            return new SmsSender.SmsResult(false, "未配置手机号");
        }
        if (huaweiSmsSender.configured()) {
            return huaweiSmsSender.send(phone, content);
        }
        // 演示实现：不接真实短信网关，只生成并记录待发送内容
        log.info("[模拟短信] to={} content={}", maskPhone(phone), content);
        return new SmsSender.SmsResult(true, "演示短信通道已生成待发送内容（未配置云短信凭据）");
    }

    /** 当前是否已接入真实短信网关，供设置页展示通道状态 */
    public boolean realChannelEnabled() {
        return huaweiSmsSender.configured();
    }

    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
