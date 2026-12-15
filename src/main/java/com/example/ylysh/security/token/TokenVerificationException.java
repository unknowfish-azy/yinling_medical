package com.example.ylysh.security.token;

/**
 * 令牌校验失败异常：携带统一错误码，由调用方决定响应体与跳转策略。
 */
public class TokenVerificationException extends RuntimeException {

    private final TokenErrorCode errorCode;

    public TokenVerificationException(TokenErrorCode errorCode) {
        this(errorCode, errorCode.defaultMessage());
    }

    public TokenVerificationException(TokenErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public TokenErrorCode getErrorCode() {
        return errorCode;
    }
}
