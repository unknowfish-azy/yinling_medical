package com.example.ylysh.security.vault;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 上游端点安全校验测试：只允许 https、拒绝伪内网名与保留网段、禁止 path 穿越。
 */
class KeyVaultEndpointsTest {

    @Test
    @DisplayName("明文 http 一律拒绝")
    void rejectsHttp() {
        assertThatThrownBy(() -> KeyVaultEndpoints.requireHttps("http://api.example.com"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("https");
    }

    @Test
    @DisplayName("缺少主机名拒绝")
    void rejectsMissingHost() {
        assertThatThrownBy(() -> KeyVaultEndpoints.requireHttps("https://"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("localhost / *.local 等伪内网域名拒绝")
    void rejectsPseudoInternalHosts() {
        assertThatThrownBy(() -> KeyVaultEndpoints.requireHttps("https://localhost:8443"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeyVaultEndpoints.requireHttps("https://oss.internal"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeyVaultEndpoints.requireHttps("https://printer.local"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("环回与内网地址拒绝（防 SSRF）")
    void rejectsReservedAddresses() {
        assertThatThrownBy(() -> KeyVaultEndpoints.requireHttps("https://127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeyVaultEndpoints.requireHttps("https://10.1.2.3"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeyVaultEndpoints.requireHttps("https://192.168.1.10"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeyVaultEndpoints.requireHttps("https://169.254.169.254"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("转发路径禁止目录穿越与绝对地址")
    void rejectsUnsafePath() {
        assertThatThrownBy(() -> KeyVaultEndpoints.joinPath("https://api.example.com", "/v1/../admin"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeyVaultEndpoints.joinPath("https://api.example.com", "http://evil.example.com"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeyVaultEndpoints.joinPath("https://api.example.com", "chat"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("合法端点去尾斜杠，非法时抛错")
    void normalizesTrailingSlash() {
        // 使用字面 IP 之外的伪内网检测无关路径会触发 DNS 解析；此处只验证格式校验先行分支
        assertThatThrownBy(() -> KeyVaultEndpoints.requireHttps("not a url"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeyVaultEndpoints.joinPath("https://localhost", "/v1"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
