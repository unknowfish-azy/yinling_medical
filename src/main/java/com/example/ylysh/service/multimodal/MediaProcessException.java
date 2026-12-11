package com.example.ylysh.service.multimodal;

/**
 * 多模态处理失败：由抽取器与外部工具抛出，由 {@link MediaAssetService} 收敛成资产状态与用户提示。
 * <p>
 * 与 {@code LlmClientService.LlmException} 一样区分「可重试」与「不可重试」：
 * 外部进程超时、传输层中断属于可重试，格式本身不支持或文件已损坏重试多少次都一样，
 * 管理端不必对后者开放无意义的重试。
 */
public class MediaProcessException extends RuntimeException {

    private final boolean retryable;

    public MediaProcessException(String message) {
        this(message, null, false);
    }

    public MediaProcessException(String message, Throwable cause) {
        this(message, cause, false);
    }

    public MediaProcessException(String message, Throwable cause, boolean retryable) {
        super(message, cause);
        this.retryable = retryable;
    }

    /** 是否值得让管理端重试（超时、进程被杀等临时故障） */
    public boolean retryable() {
        return retryable;
    }
}
