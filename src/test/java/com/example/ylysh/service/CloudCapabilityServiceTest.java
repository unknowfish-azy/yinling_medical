package com.example.ylysh.service;

import com.example.ylysh.service.ModerationService.ModerationResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.File;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 华为云能力中心自检逻辑单元测试：不发起真实网络请求，只验证状态聚合与降级行为。
 */
@ExtendWith(MockitoExtension.class)
class CloudCapabilityServiceTest {

    @Mock
    private HuaweiCloudService huaweiCloudService;
    @Mock
    private HuaweiOcrService huaweiOcrService;
    @Mock
    private ModerationService moderationService;

    private CloudCapabilityService service(String ak, String sk, String projectId) {
        return new CloudCapabilityService(huaweiCloudService, huaweiOcrService, moderationService,
                ak, sk, projectId, "cn-north-4", "");
    }

    @Test
    @DisplayName("未配置凭据时四项能力均标记为未配置，且 AK 脱敏")
    void unconfiguredShouldMarkAllUnavailable() {
        Map<String, Object> status = service("", "", "").status();

        assertFalse((Boolean) status.get("configured"));
        assertEquals("未配置", status.get("akMasked"));
        List<Map<String, Object>> capabilities = capabilities(status);
        assertEquals(4, capabilities.size());
        capabilities.forEach(item -> assertEquals("unconfigured", item.get("status")));
    }

    @Test
    @DisplayName("已配置但未自检时状态为待测试")
    void configuredWithoutProbeShouldBeUntested() {
        Map<String, Object> status = service("HPUARX99PRVVN7V9OO2K", "secret-sk", "project-id").status();

        assertTrue((Boolean) status.get("configured"));
        assertEquals("HPUA****OO2K", status.get("akMasked"));
        capabilities(status).forEach(item -> assertEquals("untested", item.get("status")));
    }

    @Test
    @DisplayName("真实调用成功时四项能力均为调用正常并记录耗时")
    void probeAllShouldMarkReadyWhenCallsSucceed() {
        when(huaweiCloudService.synthesize(anyString())).thenReturn(new byte[]{1, 2, 3, 4});
        when(huaweiCloudService.speechToText(any(File.class))).thenReturn("灵犀守护提醒您按时服药");
        when(huaweiOcrService.recognizeRawText(any(byte[].class))).thenReturn("阿莫西林胶囊 0.25g");
        when(moderationService.checkText(anyString()))
                .thenReturn(new ModerationResult(ModerationService.PASS, "normal", "pass", null));

        Map<String, Object> result = service("HPUARX99PRVVN7V9OO2K", "secret-sk", "project-id").probeAll();

        assertEquals(false, result.get("probeSkipped"));
        capabilities(result).forEach(item -> {
            assertEquals("ready", item.get("status"));
            assertTrue(((Number) item.get("latencyMs")).longValue() >= 0);
        });
        assertEquals("识别结果：灵犀守护提醒您按时服药", capability(result, "asr").get("output"));
        assertTrue(String.valueOf(capability(result, "ocr").get("output")).contains("阿莫西林胶囊"));
    }

    @Test
    @DisplayName("TTS 失败时 ASR 自动跳过，业务降级不影响页面")
    void probeShouldDegradeWhenTtsFails() {
        when(huaweiCloudService.synthesize(anyString())).thenThrow(new IllegalStateException("401 Unauthorized"));

        Map<String, Object> result = service("HPUARX99PRVVN7V9OO2K", "secret-sk", "project-id").probeAll();

        assertEquals("failed", capability(result, "tts").get("status"));
        assertEquals("401 Unauthorized", capability(result, "tts").get("error"));
        assertEquals("failed", capability(result, "asr").get("status"));
        assertTrue(String.valueOf(capability(result, "asr").get("error")).contains("跳过"));
    }

    @Test
    @DisplayName("内容审核接口失败时给出失败原因，便于现场判断是否已开通服务")
    void moderationFailureShouldCarryDetail() {
        when(huaweiCloudService.synthesize(anyString())).thenReturn(new byte[]{1});
        when(huaweiCloudService.speechToText(any(File.class))).thenReturn("我吃药了");
        when(huaweiOcrService.recognizeRawText(any(byte[].class))).thenReturn("阿莫西林胶囊");
        when(moderationService.checkText(anyString()))
                .thenReturn(new ModerationResult(ModerationService.FAILED, null, null, "服务未开通"));

        Map<String, Object> result = service("HPUARX99PRVVN7V9OO2K", "secret-sk", "project-id").probeAll();

        Map<String, Object> moderation = capability(result, "moderation");
        assertEquals("failed", moderation.get("status"));
        assertEquals("服务未开通", moderation.get("error"));
    }

    private List<Map<String, Object>> capabilities(Map<String, Object> data) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) data.get("capabilities");
        return list;
    }

    private Map<String, Object> capability(Map<String, Object> data, String key) {
        return capabilities(data).stream()
                .filter(item -> key.equals(item.get("key")))
                .findFirst()
                .orElseThrow();
    }
}
