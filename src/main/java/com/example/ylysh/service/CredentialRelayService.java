package com.example.ylysh.service;

/**
 * 密钥中转：任务层持内部令牌 + credentialId 调用，由管理层解密并转发第三方。
 * <p>
 * 任务层永远拿不到密钥明文，只拿到第三方模型的响应。
 */
public interface CredentialRelayService {

    /**
     * 转发一次第三方调用。
     *
     * @param credentialId 凭证ID
     * @param caller       调用方标识，用于命中凭证级白名单与审计溯源
     * @param path         第三方路径，如 /chat/completions
     * @param method       HTTP 方法
     * @param body         请求体，可为空
     * @param sourceIp     调用方来源 IP，仅写审计
     */
    RelayResponse relay(Long credentialId, String caller, String path, String method, String body, String sourceIp);

    /**
     * 第三方响应：仅状态、内容类型与正文，不含任何密钥。
     */
    record RelayResponse(int status, String contentType, String body) {
    }
}
