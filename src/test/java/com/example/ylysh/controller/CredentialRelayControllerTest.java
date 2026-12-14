package com.example.ylysh.controller;

import com.example.ylysh.service.CredentialRelayService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 密钥中转接口测试：透传第三方状态与正文，不二次包装、不泄露密钥。
 */
class CredentialRelayControllerTest {

    private CredentialRelayService relayService;
    private CredentialRelayController controller;

    @BeforeEach
    void setUp() {
        relayService = mock(CredentialRelayService.class);
        controller = new CredentialRelayController(relayService);
    }

    @Test
    @DisplayName("中转成功：状态码与正文原样透传")
    void relaysUpstreamResponse() {
        when(relayService.relay(eq(1L), eq("/chat/completions"), eq("POST"), eq("{\"x\":1}")))
                .thenReturn(new CredentialRelayService.RelayResponse(
                        200, "application/json", "{\"choices\":[]}"));

        CredentialRelayController.RelayRequest request = new CredentialRelayController.RelayRequest();
        request.setCredentialId(1L);
        request.setPath("/chat/completions");
        request.setMethod("POST");
        request.setBody("{\"x\":1}");

        ResponseEntity<String> response = controller.proxy(request);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo("{\"choices\":[]}");
        assertThat(response.getHeaders().getContentType().toString()).contains("application/json");
    }

    @Test
    @DisplayName("上游错误：状态码原样回传，不吞成 200")
    void relaysUpstreamErrorStatus() {
        when(relayService.relay(eq(2L), eq("/models"), eq("GET"), eq(null)))
                .thenReturn(new CredentialRelayService.RelayResponse(
                        429, "application/json", "{\"error\":\"rate limited\"}"));

        CredentialRelayController.RelayRequest request = new CredentialRelayController.RelayRequest();
        request.setCredentialId(2L);
        request.setPath("/models");
        request.setMethod("GET");

        ResponseEntity<String> response = controller.proxy(request);

        assertThat(response.getStatusCode().value()).isEqualTo(429);
        assertThat(response.getBody()).contains("rate limited");
    }
}
