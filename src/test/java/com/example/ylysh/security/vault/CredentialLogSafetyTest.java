package com.example.ylysh.security.vault;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.mapper.ApiCredentialAuditMapper;
import com.example.ylysh.mapper.ApiCredentialMapper;
import com.example.ylysh.service.impl.ApiCredentialServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 日志安全测试：凭证全生命周期操作产生的日志不得包含明文密钥。
 */
class CredentialLogSafetyTest {

    /** 测试专用假密钥，禁止在测试中使用真实凭证 */
    private static final String SECRET = "sk-unittest-log-0000000000";

    private ApiCredentialMapper mapper;
    private ApiCredentialAuditMapper auditMapper;
    private ApiCredentialServiceImpl service;
    private ListAppender<ILoggingEvent> appender;
    private Logger logger;

    @BeforeEach
    void setUp() {
        mapper = mock(ApiCredentialMapper.class);
        auditMapper = mock(ApiCredentialAuditMapper.class);
        String kek = Base64.getEncoder().encodeToString(new byte[32]);
        service = new ApiCredentialServiceImpl(mapper, auditMapper, new KeyVaultCrypto(kek));

        AtomicReference<ApiCredential> saved = new AtomicReference<>();
        when(mapper.insert(any(ApiCredential.class))).thenAnswer(invocation -> {
            ApiCredential entity = invocation.getArgument(0);
            entity.setId(1L);
            saved.set(entity);
            return 1;
        });
        when(mapper.updateById(any(ApiCredential.class))).thenReturn(1);
        when(mapper.selectById(1L)).thenAnswer(invocation -> saved.get());

        logger = (Logger) LoggerFactory.getLogger(ApiCredentialServiceImpl.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
    }

    @Test
    @DisplayName("创建/更新/删除/解析全程日志不含明文密钥")
    void logsNeverContainPlaintextSecret() {
        ApiCredentialRequest request = new ApiCredentialRequest();
        request.setName("deepseek");
        request.setChannel("llm");
        request.setEndpoint("https://api.deepseek.com/anthropic");
        request.setModel("deepseek-chat");
        request.setSecret(SECRET);

        service.create(request, "admin:1");
        service.changeStatus(1L, ApiCredential.STATUS_ACTIVE, "admin:1");
        service.resolve(1L, "audit-test");
        service.delete(1L, "admin:1");

        assertThat(appender.list)
                .noneSatisfy(event -> assertThat(event.getFormattedMessage())
                        .doesNotContain(SECRET));
        // 保险起见再对原始消息与参数做一次字节级检查
        String all = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + b);
        assertThat(all.getBytes(StandardCharsets.UTF_8))
                .doesNotContain(SECRET.getBytes(StandardCharsets.UTF_8));
    }
}
