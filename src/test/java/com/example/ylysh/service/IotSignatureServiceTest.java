package com.example.ylysh.service;

import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotReportNonce;
import com.example.ylysh.mapper.IotReportNonceMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 匿名 SOS 设备签名校验测试：复用 IoT HMAC + 时间窗 + nonce 防重放。
 */
@ExtendWith(MockitoExtension.class)
class IotSignatureServiceTest {

    @Mock
    private IotDeviceService iotDeviceService;
    @Mock
    private IotReportNonceMapper iotReportNonceMapper;

    private IotSignatureService service;
    private IotDevice device;

    @BeforeEach
    void setUp() {
        service = new IotSignatureService(iotDeviceService, iotReportNonceMapper);
        device = new IotDevice();
        device.setDeviceSn("SN-1");
        device.setDeviceSecret("secret");
        // 各用例使用不同 SN，这里宽松桩避免严格模式误报未使用/参数不匹配
        lenient().when(iotDeviceService.findBySn("SN-1")).thenReturn(device);
    }

    @Test
    void verifySosReturnsDeviceForValidSignature() {
        long timestamp = System.currentTimeMillis() / 1000;
        String nonce = "n-1";
        String signature = sign(device, timestamp, nonce);

        IotDevice result = service.verifySos("SN-1", timestamp, nonce, signature);

        assertThat(result).isSameAs(device);
    }

    @Test
    void verifySosRejectsBadSignature() {
        long timestamp = System.currentTimeMillis() / 1000;

        assertThatThrownBy(() -> service.verifySos("SN-1", timestamp, "n-1", "deadbeef"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("签名校验失败");
    }

    @Test
    void verifySosRejectsUnregisteredDevice() {
        assertThatThrownBy(() -> service.verifySos("SN-404", 1L, "n", "sig"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("设备未注册");
    }

    @Test
    void verifySosRejectsMissingParameters() {
        assertThatThrownBy(() -> service.verifySos("SN-1", null, "n", "sig"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少设备签名参数");
    }

    @Test
    void verifySosRejectsStaleTimestamp() {
        long stale = System.currentTimeMillis() / 1000 - 3600;

        assertThatThrownBy(() -> service.verifySos("SN-1", stale, "n", "sig"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("时间戳超出允许范围");
    }

    @Test
    void verifySosRejectsReplayedNonce() {
        // 纯单元测试中 required 默认 false，需显式开启才会真正注册 nonce
        ReflectionTestUtils.setField(service, "required", true);
        long timestamp = System.currentTimeMillis() / 1000;
        when(iotReportNonceMapper.insert(any(IotReportNonce.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("dup"));

        assertThatThrownBy(() -> service.verifySos("SN-1", timestamp, "n-1", sign(device, timestamp, "n-1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nonce 已使用");
    }

    @Test
    void verifySosAllowsMissingSignatureWhenSignatureNotRequired() {
        ReflectionTestUtils.setField(service, "required", false);

        IotDevice result = service.verifySos("SN-1", null, null, null);

        assertThat(result).isSameAs(device);
    }

    private String sign(IotDevice device, long timestamp, String nonce) {
        String canonical = "SN-1" + "\n" + timestamp + "\n" + nonce + "\n" + "sos" + "\n" + "\n";
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(device.getDeviceSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
