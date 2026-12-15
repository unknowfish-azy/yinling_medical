package com.example.ylysh.security.token;

/**
 * 主体令牌版本号提供者：用于「改密 / 停用 / 强制下线」时一次性失效该主体全部令牌。
 * <p>
 * 默认实现由 {@link CachedTokenVersionProvider} 提供（账号表 {@code token_version} 列 + 进程内缓存，
 * 缓存 TTL 见设计文档 §4.7，目标是最坏 60 秒内生效）。
 */
public interface TokenVersionProvider {

    /**
     * 查询主体当前令牌版本号。
     *
     * @param audience family / elder / community / admin / service
     * @param subjectId 主体 ID
     * @return 版本号，未知主体返回 0
     */
    int currentVersion(String audience, long subjectId);

    /**
     * 版本号自增：改密 / 停用 / 强制下线后调用，使该主体已签发的全部令牌立即失效。
     *
     * @return 自增后的版本号；不支持该操作或主体不存在时返回 0
     */
    default int bump(String audience, long subjectId) {
        return 0;
    }

    /** 失效本地缓存；账号信息变更后可立即重新读取 */
    default void invalidate(String audience, long subjectId) {
    }
}
