package com.example.ylysh.security.token;

import io.jsonwebtoken.Claims;

import java.util.Set;

/**
 * 令牌校验结果：把 JWT 原始声明收敛成业务可直接消费的字段，避免各处重复解析。
 *
 * @param subjectId 主体 ID（家属/社区/管理员为账号 ID，老人为老人 ID，服务为服务标识）
 * @param role      角色声明，兼容期可能由旧令牌推断得出
 * @param audience  受众：family / elder / community / admin / service
 * @param scopes    能力集；旧令牌为空集，表示按角色默认能力处理
 * @param version   主体令牌版本号，缺省 0
 * @param jti       令牌唯一标识，可能为空（最旧格式）
 * @param kid       签发密钥标识，可能为空
 * @param legacy    是否为兼容期旧令牌（缺 aud 或 jti）
 * @param claims    原始声明，供零星字段读取
 */
public record TokenVerificationResult(
        long subjectId,
        String role,
        String audience,
        Set<String> scopes,
        int version,
        String jti,
        String kid,
        boolean legacy,
        Claims claims) {
}
