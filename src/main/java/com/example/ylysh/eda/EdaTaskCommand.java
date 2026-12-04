package com.example.ylysh.eda;

/**
 * 创建任务的入参。timeoutSeconds 由调用方按场景决定，缺省走配置。
 */
public record EdaTaskCommand(String scene,
                             Long userId,
                             Long elderId,
                             String question,
                             String inputJson,
                             String requestId,
                             String traceId,
                             String idempotencyKey,
                             Integer priority,
                             Integer maxAttempts,
                             int timeoutSeconds) {
}
