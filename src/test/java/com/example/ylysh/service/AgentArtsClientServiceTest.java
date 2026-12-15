package com.example.ylysh.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AgentArts 客户端测试：配置判定、SSE 增量解析与失败兜底。
 * 不打真实网络，只锁「平台返回什么形状，我们能不能稳定拼出答复」。
 */
@DisplayName("AgentArts 平台智能体客户端")
class AgentArtsClientServiceTest {

    private final AgentArtsClientService service = new AgentArtsClientService(new ObjectMapper());

    private void configure(String endpoint, String projectId, String agentId, String token) {
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "endpoint", endpoint);
        ReflectionTestUtils.setField(service, "projectId", projectId);
        ReflectionTestUtils.setField(service, "agentId", agentId);
        ReflectionTestUtils.setField(service, "authToken", token);
    }

    @Test
    @DisplayName("未配置：直接返回失败原因，不发网络请求")
    void notConfiguredReturnsReason() {
        AgentArtsClientService.InvocationResult result = service.invoke("今天吃药了吗", "c-1");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("未配置");
        assertThat(service.isConfigured()).isFalse();
    }

    @Test
    @DisplayName("配置判定：缺任一必填项都视为未配置")
    void configuredRequiresAllFields() {
        configure("https://agentarts.example.com", "p-1", "a-1", "");
        assertThat(service.isConfigured()).isFalse();

        configure("https://agentarts.example.com", "p-1", "", "token");
        assertThat(service.isConfigured()).isFalse();

        configure("https://agentarts.example.com", "p-1", "a-1", "token");
        assertThat(service.isConfigured()).isTrue();

        ReflectionTestUtils.setField(service, "enabled", false);
        assertThat(service.isConfigured()).isFalse();
    }

    @Test
    @DisplayName("状态：不暴露密钥本身，只说明鉴权方式")
    void statusHidesSecret() {
        configure("https://agentarts.example.com", "p-1", "a-1", "iam-token-value");

        Map<String, Object> status = service.status();

        assertThat(status.get("configured")).isEqualTo(true);
        assertThat(status.get("auth")).isEqualTo("iam-token");
        assertThat(status.toString()).doesNotContain("iam-token-value");
    }

    @Test
    @DisplayName("SSE 解析：只拼接 event=message 的增量片段，忽略统计与心跳")
    void parsesSseMessages() {
        String body = """
                data:{"event":"message","content":"建议"}
                data:{"event":"message","content":"先关注"}
                data:{"event":"message","content":"李建国"}
                data:{"event":"statistic_data","latency":{"overall":1.97}}

                data:[DONE]
                """;

        assertThat(service.parse(body)).isEqualTo("建议先关注李建国");
    }

    @Test
    @DisplayName("SSE 解析：单条坏片段不影响其它片段")
    void skipsBrokenChunk() {
        String body = "data:{\"event\":\"message\",\"content\":\"A\"}\ndata:not-json\ndata:{\"event\":\"message\",\"content\":\"B\"}";

        assertThat(service.parse(body)).isEqualTo("AB");
    }

    @Test
    @DisplayName("JSON 解析：平台不走 SSE 时取 content / answer / data")
    void parsesPlainJson() {
        assertThat(service.parse("{\"content\":\"直接返回\"}")).isEqualTo("直接返回");
        assertThat(service.parse("{\"answer\":\"答案\"}")).isEqualTo("答案");
        assertThat(service.parse("{\"data\":\"数据体\"}")).isEqualTo("数据体");
        assertThat(service.parse("")).isEmpty();
        assertThat(service.parse("not-json")).isEmpty();
    }
}
