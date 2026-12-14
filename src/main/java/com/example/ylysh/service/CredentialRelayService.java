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
     * @param path         第三方路径，如 /chat/completions
     * @param method       HTTP 方法
     * @param body         请求体，可为空
     */
    RelayResponse relay(Long credentialId, String path, String method, String body);

    /**
     * 第三方响应：仅状态、内容类型与正文，不含任何密钥。
     */
    record RelayResponse(int status, String contentType, String body) {
    }
}
