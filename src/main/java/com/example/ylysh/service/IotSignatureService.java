package com.example.ylysh.service;

import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.entity.IotReportNonce;
import com.example.ylysh.mapper.IotReportNonceMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;

/**
 * IoT 上报安全校验：HMAC-SHA256 签名 + 时间窗 + nonce 幂等去重。
 * <p>
 * 签名串格式（换行分隔，任一字段为空则用空字符串）：
 * deviceSn \n timestamp \n nonce \n eventType \n valueInt \n valueText
 * <p>
 * 真实设备在产线烧录 deviceSecret；网页模拟器通过家属端鉴权接口获取演示密钥。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IotSignatureService {

    private static final long MAX_SKEW_SECONDS = 300;

    private final IotDeviceService iotDeviceService;
    private final IotReportNonceMapper iotReportNonceMapper;

    @Value("${iot.signature.required:true}")
    private boolean required;

    public boolean required() {
        return required;
    }

    /**
     * 校验签名与时间窗。签名关闭时直接返回，便于本地联调。
     *
     * @throws IllegalArgumentException 缺少参数、时间戳越界或签名不匹配
     */
    public void verify(IotEvent event, Long timestamp, String nonce, String signature) {
        if (!required) {
            return;
        }
        if (timestamp == null || isBlank(nonce) || isBlank(signature)) {
            throw new IllegalArgumentException(
                    "缺少设备签名参数：X-IoT-Timestamp / X-IoT-Nonce / X-IoT-Signature");
        }
        long nowSeconds = System.currentTimeMillis() / 1000;
        if (Math.abs(nowSeconds - timestamp) > MAX_SKEW_SECONDS) {
            throw new IllegalArgumentException("设备时间戳超出允许范围（±5 分钟），请校准设备时钟");
        }
        IotDevice device = iotDeviceService.findBySn(event.getDeviceSn());
        if (device == null) {
            throw new IllegalArgumentException("设备未注册：" + event.getDeviceSn());
        }
        String secret = device.getDeviceSecret();
        if (isBlank(secret)) {
            throw new IllegalArgumentException("设备尚未绑定密钥，请先完成设备密钥下发");
        }
        String expected = hmacSha256(secret, canonical(event, timestamp, nonce));
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("设备签名校验失败");
        }
    }

    /**
     * 登记 nonce，重复则判定为重放。
     *
     * @return true-首次上报，false-重复上报
     */
    public boolean registerNonce(String deviceSn, String nonce) {
        if (!required) {
            return true;
        }
        IotReportNonce record = new IotReportNonce();
        record.setDeviceSn(deviceSn);
        record.setNonce(nonce);
        record.setCreateTime(LocalDateTime.now());
        try {
            iotReportNonceMapper.insert(record);
            return true;
        } catch (DuplicateKeyException e) {
            log.warn("检测到 IoT 重放上报：deviceSn={}，nonce={}", deviceSn, nonce);
            return false;
        }
    }

    public String canonical(IotEvent event, long timestamp, String nonce) {
        return event.getDeviceSn() + "\n"
                + timestamp + "\n"
                + nonce + "\n"
                + (event.getEventType() == null ? "" : event.getEventType().trim()) + "\n"
                + (event.getValueInt() == null ? "" : event.getValueInt()) + "\n"
                + (event.getValueText() == null ? "" : event.getValueText());
    }

    private String hmacSha256(String secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("设备签名计算失败", e);
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
