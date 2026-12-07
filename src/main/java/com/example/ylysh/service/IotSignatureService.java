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
    /** 匿名 SOS 呼救使用的签名事件类型，与设备上报的 iot_event 区分 */
    private static final String SOS_EVENT_TYPE = "sos";
    private static final String SOS_NONCE_PREFIX = "sos:";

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
        checkSignature(device, canonical(event, timestamp, nonce), signature);
    }

    /**
     * 校验匿名 SOS 呼救的设备签名并返回已绑定设备。
     * <p>
     * 复用 IoT 的 HMAC-SHA256 + 时间窗 + nonce 防重放：签名串与 IotEvent 一致，
     * 取 {@code eventType=sos}、{@code valueInt/valueText} 为空，即
     * {@code deviceSn \n timestamp \n nonce \n sos \n \n }。
     * 签名开关关闭（dev/eval）且未携带任何签名要素时直接放行，便于旧客户端联调；
     * 一旦携带签名要素则必须校验通过，避免错误签名被静默放行。
     *
     * @return 设备已注册时返回对应设备（含绑定老人）
     * @throws IllegalArgumentException 设备未注册、缺少签名、时间戳越界、nonce 重放或签名不匹配
     */
    public IotDevice verifySos(String deviceSn, Long timestamp, String nonce, String signature) {
        IotDevice device = iotDeviceService.findBySn(deviceSn);
        if (device == null) {
            throw new IllegalArgumentException("设备未注册：" + deviceSn);
        }
        boolean hasSignature = timestamp != null || !isBlank(nonce) || !isBlank(signature);
        if (!required && !hasSignature) {
            return device;
        }
        if (timestamp == null || isBlank(nonce) || isBlank(signature)) {
            throw new IllegalArgumentException(
                    "缺少设备签名参数：X-IoT-Timestamp / X-IoT-Nonce / X-IoT-Signature");
        }
        long nowSeconds = System.currentTimeMillis() / 1000;
        if (Math.abs(nowSeconds - timestamp) > MAX_SKEW_SECONDS) {
            throw new IllegalArgumentException("设备时间戳超出允许范围（±5 分钟），请校准设备时钟");
        }
        IotEvent event = new IotEvent();
        event.setDeviceSn(deviceSn);
        event.setEventType(SOS_EVENT_TYPE);
        // 先验签再登记 nonce，避免无效签名消耗 nonce 造成拒绝服务
        checkSignature(device, canonical(event, timestamp, nonce), signature);
        if (!registerNonce(deviceSn, SOS_NONCE_PREFIX + nonce)) {
            throw new IllegalArgumentException("nonce 已使用，疑似重放呼救");
        }
        return device;
    }

    /** 校验设备密钥与 HMAC-SHA256 签名 */
    private void checkSignature(IotDevice device, String canonical, String signature) {
        String secret = device.getDeviceSecret();
        if (isBlank(secret)) {
            throw new IllegalArgumentException("设备尚未绑定密钥，请先完成设备密钥下发");
        }
        String expected = hmacSha256(secret, canonical);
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
