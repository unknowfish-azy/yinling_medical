package com.example.ylysh.eda;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 错误码文案只负责翻译，不负责编造。
 * <p>
 * 这里的用例锁住一个已经踩过的坑：成功任务的 errorCode 为空，
 * 若 messageOf(null) 兜底成 INTERNAL，接口会给每条成功任务挂上
 * 「服务内部错误，请稍后重试」，前端列表直接变成一片红。
 */
class EdaErrorCodeTest {

    @Test
    @DisplayName("没有错误码时不编造错误文案")
    void nullCodeMeansNoError() {
        assertNull(EdaErrorCode.messageOf(null));
        assertNull(EdaErrorCode.messageOf(""));
        assertNull(EdaErrorCode.messageOf("   "));
    }

    @Test
    @DisplayName("已知错误码翻译成给人看的一句话")
    void knownCodeTranslated() {
        assertEquals("任务执行超时", EdaErrorCode.messageOf("TIMEOUT"));
        assertEquals("执行中断，已重新排队", EdaErrorCode.messageOf("LEASE_LOST"));
        // 大小写与空格都不该影响翻译，避免上游写脏数据后前端空白
        assertEquals("任务执行超时", EdaErrorCode.messageOf(" timeout "));
    }

    @Test
    @DisplayName("不认识的错误码才兜底成内部错误")
    void unknownCodeFallsBackToInternal() {
        assertEquals(EdaErrorCode.INTERNAL.message(), EdaErrorCode.messageOf("SOMETHING_NEW"));
    }
}
