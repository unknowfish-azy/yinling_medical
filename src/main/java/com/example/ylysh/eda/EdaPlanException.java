package com.example.ylysh.eda;

/**
 * 规划或工具调用失败，携带对外错误码。运行时按码决定"可重试"还是"直接失败"。
 */
public class EdaPlanException extends RuntimeException {

    private final EdaErrorCode code;

    public EdaPlanException(EdaErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public EdaPlanException(EdaErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public EdaErrorCode code() {
        return code;
    }
}
