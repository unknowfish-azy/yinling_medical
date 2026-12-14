package com.example.ylysh.security.vault;

import com.example.ylysh.dto.ApiCredentialTestResult;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.service.ApiCredentialService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 凭证健康探测测试：失败自动禁用、成功不干预、未配置地址跳过、开关关闭不执行。
 */
class CredentialHealthProbeTaskTest {

    private ApiCredentialService credentialService;
    private KeyVaultHealthProperties properties;
    private CredentialHealthProbeTask task;

    @BeforeEach
    void setUp() {
        credentialService = mock(ApiCredentialService.class);
        properties = new KeyVaultHealthProperties();
        task = new CredentialHealthProbeTask(credentialService, properties);
    }

    private ApiCredential credential(Long id, String status, String endpoint) {
        ApiCredential credential = new ApiCredential();
        credential.setId(id);
        credential.setName("cred-" + id);
        credential.setStatus(status);
        credential.setEndpoint(endpoint);
        return credential;
    }

    @Test
    @DisplayName("探测失败：自动禁用并写审计，操作人为 system:health-check")
    void probeFailureDisablesCredential() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(1L, ApiCredential.STATUS_ACTIVE, "https://api.example.com")));
        when(credentialService.test(eq(1L), eq("system:health-check")))
                .thenReturn(new ApiCredentialTestResult(false, 401, 5, "鉴权失败"));

        task.probe();

        verify(credentialService).changeStatus(1L, ApiCredential.STATUS_DISABLED, "system:health-check");
    }

    @Test
    @DisplayName("探测成功：不禁用")
    void probeSuccessKeepsEnabled() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(2L, ApiCredential.STATUS_ACTIVE, "https://api.example.com")));
        when(credentialService.test(eq(2L), eq("system:health-check")))
                .thenReturn(new ApiCredentialTestResult(true, 200, 20, "连通"));

        task.probe();

        verify(credentialService, never()).changeStatus(anyLong(), eq(ApiCredential.STATUS_DISABLED),
                eq("system:health-check"));
    }

    @Test
    @DisplayName("未配置接口地址的启用凭证：跳过探测，不误禁用")
    void blankEndpointIsSkipped() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(3L, ApiCredential.STATUS_ACTIVE, " ")));

        task.probe();

        verify(credentialService, never()).test(anyLong(), eq("system:health-check"));
    }

    @Test
    @DisplayName("开关关闭：不执行任何探测")
    void disabledSkipsEverything() {
        properties.setEnabled(false);

        task.probe();

        verify(credentialService, never()).list(null);
    }
}
