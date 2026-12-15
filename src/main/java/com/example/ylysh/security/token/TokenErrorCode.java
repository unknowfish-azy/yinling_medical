package com.example.ylysh.security.token;

/**
 * 统一令牌错误码（设计文档 §15.A）。
 * <p>
 * 语义约定：401 表示「未通过认证」，403 表示「已认证但无权」，429 表示触发限流。
 * 阶段 1 只定义错误码与校验顺序，不改变现有拦截器的响应文案。
 */
public enum TokenErrorCode {

    /** 未携带令牌 */
    TOKEN_MISSING(401, "未登录，请先登录"),
    /** 结构损坏、无法解析为 JWT */
    TOKEN_INVALID(401, "登录状态无效，请重新登录"),
    /** 令牌头部的 kid 不在已配置密钥中 */
    TOKEN_KEY_UNKNOWN(401, "登录状态无效，请重新登录"),
    /** 签名校验不通过 */
    TOKEN_SIGNATURE_INVALID(401, "登录状态无效，请重新登录"),
    /** 已过期 */
    TOKEN_EXPIRED(401, "登录状态已过期，请重新登录"),
    /** 尚未生效（nbf 在未来） */
    TOKEN_NOT_YET_VALID(401, "登录状态无效，请重新登录"),
    /** 已吊销：jti 命中黑名单或令牌版本号落后 */
    TOKEN_REVOKED(401, "登录状态已失效，请重新登录"),
    /** 账号停用，区别于「令牌失效」，前端不应跳登录页重试 */
    ACCOUNT_DISABLED(401, "账号已停用，请联系管理员"),
    /** 受众不匹配：令牌不属于当前端 */
    AUDIENCE_MISMATCH(403, "该接口仅对应端可访问，请切换对应端登录"),
    /** 角色越界 */
    FORBIDDEN(403, "当前账号无权访问该接口"),
    /** 数据域不足 */
    DATA_SCOPE_DENIED(403, "当前账号无权访问该数据"),
    /** 刷新令牌无效或已被使用 */
    TOKEN_REFRESH_INVALID(401, "登录已失效，请重新登录"),
    /** 触发频率限制 */
    RATE_LIMITED(429, "操作过于频繁，请稍后再试");

    private final int httpStatus;
    private final String defaultMessage;

    TokenErrorCode(int httpStatus, String defaultMessage) {
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String defaultMessage() {
        return defaultMessage;
    }
}
