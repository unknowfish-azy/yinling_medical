package com.example.ylysh.security.kms;

/**
 * 密钥读取抽象：业务代码只依赖该接口，不感知密钥来自环境变量、KMS 还是本地文件。
 */
public interface SecretProvider {

    /**
     * 按名称读取密钥。
     *
     * @param name 密钥名称，例如 {@code yinling/prod/jwt-secret}
     * @return 密钥明文；调用方不得记录日志
     * @throws KmsSecretException 读取失败、超时或返回非法
     */
    String getSecret(String name);
}