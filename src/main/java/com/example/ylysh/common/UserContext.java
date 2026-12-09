package com.example.ylysh.common;

/**
 * 当前登录身份上下文，由 AuthInterceptor 写入、请求结束后清理。
 * <p>
 * 家属端：userId 为 family_user.id；老人端：userId 为 elder.id。
 */
public final class UserContext {

    /** 家属端角色 */
    public static final String ROLE_FAMILY = "family";
    /** 老人端角色 */
    public static final String ROLE_ELDER = "elder";
    /** 社区端角色（网格员 / 社区医生） */
    public static final String ROLE_COMMUNITY = "community";
    /** 管理员角色：仅可访问管理后台接口 */
    public static final String ROLE_ADMIN = "admin";
    /** 服务间调用身份：由服务令牌识别，无用户 ID */
    public static final String ROLE_SERVICE = "service";

    private static final ThreadLocal<Long> USER_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> ROLE = new ThreadLocal<>();

    private UserContext() {
    }

    public static void setUserId(Long userId) {
        USER_ID.set(userId);
    }

    public static Long getUserId() {
        return USER_ID.get();
    }

    public static void setRole(String role) {
        ROLE.set(role);
    }

    public static String getRole() {
        return ROLE.get();
    }

    public static boolean isElder() {
        return ROLE_ELDER.equals(ROLE.get());
    }

    public static boolean isCommunity() {
        return ROLE_COMMUNITY.equals(ROLE.get());
    }

    public static boolean isAdmin() {
        return ROLE_ADMIN.equals(ROLE.get());
    }

    public static void clear() {
        USER_ID.remove();
        ROLE.remove();
    }
}
