package com.example.ylysh.security.token;

import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyUserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 账号表令牌版本号实现（设计文档 §4.3 / §4.7）。
 * <p>
 * 读取路径带进程内缓存（默认 60 秒），使令牌校验保持零数据库访问；
 * 改密 / 停用 / 强制下线时调用 {@link #bump(String, long)} 自增版本号并立刻失效缓存，
 * 本实例内即时生效，其他实例最迟在缓存 TTL 后生效。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CachedTokenVersionProvider implements TokenVersionProvider {

    private final FamilyUserService familyUserService;
    private final ElderService elderService;
    private final CommunityUserService communityUserService;
    private final AdminUserService adminUserService;
    private final TokenProperties properties;

    /** 缓存键：受众 + 主体 ID */
    private final Map<String, CachedVersion> cache = new ConcurrentHashMap<>();

    @Override
    public int currentVersion(String audience, long subjectId) {
        if (subjectId <= 0 || audience == null) {
            return 0;
        }
        long ttlMillis = properties.getVerCacheTtlSeconds() * 1000L;
        String key = key(audience, subjectId);
        long now = System.currentTimeMillis();
        if (ttlMillis > 0) {
            CachedVersion cached = cache.get(key);
            if (cached != null && cached.expireAt > now) {
                return cached.version;
            }
        }
        int version = loadVersion(audience, subjectId);
        if (ttlMillis > 0) {
            cache.put(key, new CachedVersion(version, now + ttlMillis));
        }
        return version;
    }

    /** 失效指定主体的缓存；账号变更后调用，避免等待 TTL 自然过期 */
    @Override
    public void invalidate(String audience, long subjectId) {
        cache.remove(key(audience, subjectId));
    }

    /**
     * 版本号自增：使该主体已签发的全部令牌立即失效。
     *
     * @return 自增后的版本号；主体不存在或受众不支持时返回 0
     */
    @Override
    public int bump(String audience, long subjectId) {
        int next = 0;
        if (UserContext.ROLE_FAMILY.equals(audience)) {
            FamilyUser user = familyUserService.getById(subjectId);
            if (user == null) {
                return 0;
            }
            next = versionOf(user.getTokenVersion()) + 1;
            user.setTokenVersion(next);
            familyUserService.updateById(user);
        } else if (UserContext.ROLE_ELDER.equals(audience)) {
            Elder elder = elderService.getById(subjectId);
            if (elder == null) {
                return 0;
            }
            next = versionOf(elder.getTokenVersion()) + 1;
            elder.setTokenVersion(next);
            elderService.updateById(elder);
        } else if (UserContext.ROLE_COMMUNITY.equals(audience)) {
            CommunityUser staff = communityUserService.getById(subjectId);
            if (staff == null) {
                return 0;
            }
            next = versionOf(staff.getTokenVersion()) + 1;
            staff.setTokenVersion(next);
            communityUserService.updateById(staff);
        } else if (UserContext.ROLE_ADMIN.equals(audience)) {
            AdminUser admin = adminUserService.getById(subjectId);
            if (admin == null) {
                return 0;
            }
            next = versionOf(admin.getTokenVersion()) + 1;
            admin.setTokenVersion(next);
            adminUserService.updateById(admin);
        } else {
            return 0;
        }
        invalidate(audience, subjectId);
        log.info("令牌版本号已自增：audience={} subjectId={} ver={}", audience, subjectId, next);
        return next;
    }

    private int loadVersion(String audience, long subjectId) {
        if (UserContext.ROLE_FAMILY.equals(audience)) {
            FamilyUser user = familyUserService.getById(subjectId);
            return user == null ? 0 : versionOf(user.getTokenVersion());
        }
        if (UserContext.ROLE_ELDER.equals(audience)) {
            Elder elder = elderService.getById(subjectId);
            return elder == null ? 0 : versionOf(elder.getTokenVersion());
        }
        if (UserContext.ROLE_COMMUNITY.equals(audience)) {
            CommunityUser staff = communityUserService.getById(subjectId);
            return staff == null ? 0 : versionOf(staff.getTokenVersion());
        }
        if (UserContext.ROLE_ADMIN.equals(audience)) {
            AdminUser admin = adminUserService.getById(subjectId);
            return admin == null ? 0 : versionOf(admin.getTokenVersion());
        }
        // service 令牌由部署清单注入，无账号表，版本号恒为 0
        return 0;
    }

    private int versionOf(Integer version) {
        return version == null ? 0 : version;
    }

    private String key(String audience, long subjectId) {
        return audience + ":" + subjectId;
    }

    /** 缓存条目：版本号 + 过期时间戳 */
    private static final class CachedVersion {
        private final int version;
        private final long expireAt;

        private CachedVersion(int version, long expireAt) {
            this.version = version;
            this.expireAt = expireAt;
        }
    }
}
