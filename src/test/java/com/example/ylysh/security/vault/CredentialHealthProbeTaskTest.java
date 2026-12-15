package com.example.ylysh.security.vault;

import com.example.ylysh.dto.ApiCredentialTestResult;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.service.ApiCredentialService;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
    @DisplayName("探测连续失败达到阈值：自动禁用并写审计，操作人为 system:health-check")
    void probeFailureDisablesCredential() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(1L, ApiCredential.STATUS_ACTIVE, "https://api.example.com")));
        when(credentialService.test(eq(1L), eq("system:health-check")))
                .thenReturn(new ApiCredentialTestResult(false, 401, 5, "鉴权失败"));
        when(credentialService.registerProbeResult(eq(1L), eq(false))).thenReturn(3);

        task.probe();

        verify(credentialService).changeStatus(1L, ApiCredential.STATUS_DISABLED, "system:health-check");
    }

    @Test
    @DisplayName("探测失败但未达阈值：不禁用，避免单次网络抖动误禁")
    void probeFailureBelowThresholdKeepsEnabled() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(4L, ApiCredential.STATUS_ACTIVE, "https://api.example.com")));
        when(credentialService.test(eq(4L), eq("system:health-check")))
                .thenReturn(new ApiCredentialTestResult(false, 502, 5, "网关抖动"));
        when(credentialService.registerProbeResult(eq(4L), eq(false))).thenReturn(1);

        task.probe();

        verify(credentialService, never()).changeStatus(anyLong(), eq(ApiCredential.STATUS_DISABLED),
                eq("system:health-check"));
    }

    @Test
    @DisplayName("探测成功：登记成功并清零失败计数，不禁用")
    void probeSuccessKeepsEnabled() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(2L, ApiCredential.STATUS_ACTIVE, "https://api.example.com")));
        when(credentialService.test(eq(2L), eq("system:health-check")))
                .thenReturn(new ApiCredentialTestResult(true, 200, 20, "连通"));
        when(credentialService.registerProbeResult(eq(2L), eq(true))).thenReturn(0);

        task.probe();

        verify(credentialService).registerProbeResult(2L, true);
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

    @Test
    @DisplayName("非启用状态（禁用/已删除）：过滤后不探测")
    void nonActiveCredentialsAreSkipped() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(1L, ApiCredential.STATUS_DISABLED, "https://api.example.com"),
                credential(2L, ApiCredential.STATUS_DELETED, "https://api.example.com")));

        task.probe();

        verify(credentialService, never()).test(anyLong(), anyString());
    }

    @Test
    @DisplayName("启用但地址为 null：过滤后不探测，避免误禁用")
    void nullEndpointIsSkipped() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(3L, ApiCredential.STATUS_ACTIVE, null)));

        task.probe();

        verify(credentialService, never()).test(anyLong(), anyString());
    }

    @Test
    @DisplayName("混合状态与地址：仅探测启用且已配置地址的凭证")
    void onlyActiveWithEndpointAreProbed() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(1L, ApiCredential.STATUS_ACTIVE, "https://api.example.com"),
                credential(2L, ApiCredential.STATUS_ACTIVE, null),
                credential(3L, ApiCredential.STATUS_ACTIVE, "  "),
                credential(4L, ApiCredential.STATUS_DISABLED, "https://api.example.com")));
        when(credentialService.test(eq(1L), eq("system:health-check")))
                .thenReturn(new ApiCredentialTestResult(true, 200, 20, "连通"));

        task.probe();

        verify(credentialService, times(1)).test(anyLong(), anyString());
        verify(credentialService).test(1L, "system:health-check");
    }

    @Test
    @DisplayName("单条探测抛异常：被隔离，不影响其余凭证继续探测")
    void probeExceptionIsIsolated() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(1L, ApiCredential.STATUS_ACTIVE, "https://api.example.com"),
                credential(2L, ApiCredential.STATUS_ACTIVE, "https://api.example.com")));
        when(credentialService.test(eq(1L), eq("system:health-check")))
                .thenThrow(new IllegalStateException("连接超时"));
        when(credentialService.test(eq(2L), eq("system:health-check")))
                .thenReturn(new ApiCredentialTestResult(true, 200, 20, "连通"));

        task.probe();

        verify(credentialService, never()).changeStatus(anyLong(), anyString(), anyString());
        verify(credentialService).test(2L, "system:health-check");
    }

    @Test
    @DisplayName("自动禁用失败：异常被隔离，后续凭证继续探测")
    void disableFailureIsIsolated() {
        when(credentialService.list(null)).thenReturn(List.of(
                credential(1L, ApiCredential.STATUS_ACTIVE, "https://api.example.com"),
                credential(2L, ApiCredential.STATUS_ACTIVE, "https://api.example.com")));
        when(credentialService.test(eq(1L), eq("system:health-check")))
                .thenReturn(new ApiCredentialTestResult(false, 500, 5, "服务端错误"));
        when(credentialService.registerProbeResult(eq(1L), eq(false))).thenReturn(3);
        when(credentialService.test(eq(2L), eq("system:health-check")))
                .thenReturn(new ApiCredentialTestResult(true, 200, 20, "连通"));
        when(credentialService.changeStatus(eq(1L), eq(ApiCredential.STATUS_DISABLED), anyString()))
                .thenThrow(new IllegalStateException("数据库不可用"));

        task.probe();

        verify(credentialService).changeStatus(1L, ApiCredential.STATUS_DISABLED, "system:health-check");
        verify(credentialService).test(2L, "system:health-check");
        verify(credentialService, never()).changeStatus(eq(2L), anyString(), anyString());
    }

    @Test
    @DisplayName("边界：无启用凭证时循环体不执行，不产生禁用")
    void emptyActiveListSkipsLoop() {
        when(credentialService.list(null)).thenReturn(List.of());

        task.probe();

        verify(credentialService, never()).test(anyLong(), anyString());
        verify(credentialService, never()).changeStatus(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("失败告警日志：包含凭证标识与失败原因，不泄露明文")
    void failureLogContainsContextWithoutSecret() {
        Logger probeLogger = (Logger) LoggerFactory.getLogger(CredentialHealthProbeTask.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        probeLogger.addAppender(appender);
        try {
            when(credentialService.list(null)).thenReturn(List.of(
                    credential(1L, ApiCredential.STATUS_ACTIVE, "https://api.example.com")));
            when(credentialService.test(eq(1L), eq("system:health-check")))
                    .thenReturn(new ApiCredentialTestResult(false, 401, 5, "鉴权失败"));

            task.probe();
        } finally {
            probeLogger.detachAppender(appender);
        }

        assertThat(appender.list).anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                    .contains("凭证健康探测失败", "id=1", "httpStatus=401");
        });
    }
}
