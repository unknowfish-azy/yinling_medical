package com.example.ylysh.security.kms;

/**
 * KMS 读取异常。消息只包含密钥名称与状态码，不包含密钥值。
 */
public class KmsSecretException extends RuntimeException {

    private final String secretName;
    private final int statusCode;

    public KmsSecretException(String secretName, int statusCode, String message) {
        super(message);
        this.secretName = secretName;
        this.statusCode = statusCode;
    }

    public KmsSecretException(String secretName, int statusCode, String message, Throwable cause) {
        super(message, cause);
        this.secretName = secretName;
        this.statusCode = statusCode;
    }

    public KmsSecretException(String secretName, String message, Throwable cause) {
        super(message, cause);
        this.secretName = secretName;
        this.statusCode = -1;
    }

    public String secretName() {
        return secretName;
    }

    public int statusCode() {
        return statusCode;
    }
}