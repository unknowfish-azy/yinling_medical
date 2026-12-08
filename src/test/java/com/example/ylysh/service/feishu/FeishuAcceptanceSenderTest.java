package com.example.ylysh.service.feishu;

import com.example.ylysh.config.FeishuAcceptanceProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 飞书验收通知发送器：签名、模板字段、失败重试上限与禁用跳过。
 */
class FeishuAcceptanceSenderTest {

    private static final String WEBHOOK = "https://open.feishu.cn/open-apis/bot/v2/hook/test";

    private MockRestServiceServer server;
    private FeishuAcceptanceProperties properties;
    private FeishuAcceptanceSender sender;

    @BeforeEach
    void setUp() {
        properties = new FeishuAcceptanceProperties();
        properties.setWebhook(WEBHOOK);
        properties.setSecret("test-secret");
        properties.setEnabled(true);
        properties.setMaxAttempts(3);
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        sender = new FeishuAcceptanceSender(properties, builder);
    }

    private FeishuAcceptanceMessage sample() {
        return new FeishuAcceptanceMessage(
                "任务12-14 提醒响应预测基线", "AI 技术负责人",
                LocalDateTime.of(2026, 12, 8, 18, 0, 0),
                "http://localhost:8080/acceptance/1",
                "验收申请单、规则基线说明、对比报告", "PENDING",
                "CREATED",
                LocalDateTime.of(2026, 12, 10, 18, 0, 0));
    }

    @Test
    @DisplayName("签名：同一 timestamp 稳定，不同 timestamp 变化，且非空")
    void signShouldBeStableAndDistinct() {
        String first = sender.sign("secret", 1700000000L);
        String second = sender.sign("secret", 1700000000L);
        String third = sender.sign("secret", 1700000001L);

        assertNotNull(first);
        assertEquals(first, second);
        assertNotEquals(first, third);
        assertTrue(first.length() >= 32, "Base64(HmacSHA256) 长度应足够");
    }

    @Test
    @DisplayName("签名：与独立实现（Python hmac）结果一致")
    void signShouldMatchReferenceVector() {
        // 参考值由 python -c "hmac.new(b'test-secret', b'1700000000\ntest-secret', sha256)" 独立计算
        String expected = "ioThkp939qla5DvK7aF+h4LQRcKvYhihlJbNgHokY3s=";

        assertEquals(expected, sender.sign("test-secret", 1700000000L));
    }

    @Test
    @DisplayName("模板：必须包含待验收项、提交人、提交时间、入口链接、附件说明")
    void templateShouldContainAllRequiredFields() {
        String text = sender.buildText(sample());

        assertTrue(text.contains("任务12-14 提醒响应预测基线"), "缺少待验收项名称");
        assertTrue(text.contains("AI 技术负责人"), "缺少提交人");
        assertTrue(text.contains("2026-12-08 18:00:00"), "缺少提交时间");
        assertTrue(text.contains("http://localhost:8080/acceptance/1"), "缺少验收入口链接");
        assertTrue(text.contains("验收申请单"), "缺少附件说明");
        assertTrue(text.contains("【新待验收任务】"), "缺少事件标题");
    }

    @Test
    @DisplayName("发送成功：一次请求即返回成功")
    void shouldSendSuccessfully() {
        server.expect(requestTo(WEBHOOK)).andRespond(withSuccess());

        FeishuAcceptanceSender.SendResult result = sender.send(sample());

        assertTrue(result.success());
        assertEquals(1, result.attempts());
        server.verify();
    }

    @Test
    @DisplayName("失败重试：最多 3 次，超过上限返回失败并保留错误原因")
    void shouldRetryAtMostThreeTimes() {
        server.expect(requestTo(WEBHOOK)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        server.expect(requestTo(WEBHOOK)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        server.expect(requestTo(WEBHOOK)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        FeishuAcceptanceSender.SendResult result = sender.send(sample());

        assertFalse(result.success());
        assertEquals(3, result.attempts());
        assertNotNull(result.error());
        server.verify();
    }

    @Test
    @DisplayName("第 2 次成功：重试后成功，attempts=2")
    void shouldSucceedOnRetry() {
        server.expect(requestTo(WEBHOOK)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        server.expect(requestTo(WEBHOOK)).andRespond(withSuccess());

        FeishuAcceptanceSender.SendResult result = sender.send(sample());

        assertTrue(result.success());
        assertEquals(2, result.attempts());
        server.verify();
    }

    @Test
    @DisplayName("未启用：跳过发送，不发起请求")
    void shouldSkipWhenDisabled() {
        properties.setEnabled(false);

        FeishuAcceptanceSender.SendResult result = sender.send(sample());

        assertTrue(result.success());
        assertTrue(result.skipped());
        assertEquals(0, result.attempts());
    }

    @Test
    @DisplayName("webhook 未配置：直接失败且不重试")
    void shouldFailFastWhenWebhookMissing() {
        properties.setWebhook("");

        FeishuAcceptanceSender.SendResult result = sender.send(sample());

        assertFalse(result.success());
        assertEquals(0, result.attempts());
        assertNotNull(result.error());
        server.verify();
    }
}
