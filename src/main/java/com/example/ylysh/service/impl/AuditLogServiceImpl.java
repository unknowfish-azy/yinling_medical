package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AuditLog;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.mapper.AuditLogMapper;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyUserService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDateTime;

/**
 * 审计日志落库。写日志失败不能影响主业务流程，因此吞掉异常仅打印告警。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditLogServiceImpl extends ServiceImpl<AuditLogMapper, AuditLog>
        implements AuditLogService {

    private static final int MAX_DETAIL_LENGTH = 500;

    private final FamilyUserService familyUserService;
    private final ElderService elderService;
    private final CommunityUserService communityUserService;
    private final AdminUserService adminUserService;

    @Override
    public void record(String action, String targetType, Object targetId, String detail, Long elderId) {
        try {
            AuditLog logEntity = new AuditLog();
            Long userId = UserContext.getUserId();
            String role = UserContext.getRole();
            logEntity.setUserId(userId);
            logEntity.setRole(role);
            logEntity.setUsername(resolveUsername(userId, role));
            logEntity.setAction(action);
            logEntity.setTargetType(targetType);
            logEntity.setTargetId(targetId == null ? null : String.valueOf(targetId));
            logEntity.setElderId(elderId);
            logEntity.setDetail(truncate(detail));
            logEntity.setIp(resolveIp());
            logEntity.setCreateTime(LocalDateTime.now());
            save(logEntity);
        } catch (Exception e) {
            log.warn("审计日志写入失败：action={}，target={}:{}", action, targetType, targetId, e);
        }
    }

    @Override
    public void recordAs(String role, Long userId, String username, String action,
                         String targetType, Object targetId, String detail) {
        try {
            AuditLog logEntity = new AuditLog();
            logEntity.setUserId(userId);
            logEntity.setRole(role);
            logEntity.setUsername(username);
            logEntity.setAction(action);
            logEntity.setTargetType(targetType);
            logEntity.setTargetId(targetId == null ? null : String.valueOf(targetId));
            logEntity.setDetail(truncate(detail));
            logEntity.setIp(resolveIp());
            logEntity.setCreateTime(LocalDateTime.now());
            save(logEntity);
        } catch (Exception e) {
            log.warn("审计日志写入失败：action={}，target={}:{}", action, targetType, targetId, e);
        }
    }

    /** 按角色解析当前登录人的账号/姓名，找不到时退化为角色+ID */
    private String resolveUsername(Long userId, String role) {
        if (userId == null) {
            return "anonymous";
        }
        try {
            if (UserContext.ROLE_ELDER.equals(role)) {
                Elder elder = elderService.getById(userId);
                if (elder != null) {
                    return elder.getName() != null ? elder.getName() : elder.getUsername();
                }
            } else if (UserContext.ROLE_COMMUNITY.equals(role)) {
                CommunityUser user = communityUserService.getById(userId);
                if (user != null) {
                    return user.getRealName() != null ? user.getRealName() : user.getUsername();
                }
            } else if (UserContext.ROLE_ADMIN.equals(role)) {
                AdminUser admin = adminUserService.getById(userId);
                if (admin != null) {
                    return admin.getRealName() != null ? admin.getRealName() : admin.getUsername();
                }
            } else {
                FamilyUser user = familyUserService.getById(userId);
                if (user != null) {
                    return user.getUsername();
                }
            }
        } catch (Exception e) {
            log.warn("审计日志解析操作人失败：userId={}，role={}", userId, role, e);
        }
        return role + "#" + userId;
    }

    /** 优先取代理头，本地回环地址统一显示为 127.0.0.1 */
    private String resolveIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return null;
        }
        HttpServletRequest request = attributes.getRequest();
        String forwarded = request.getHeader("X-Forwarded-For");
        String ip = forwarded != null && !forwarded.isBlank()
                ? forwarded.split(",")[0].trim()
                : request.getRemoteAddr();
        if ("0:0:0:0:0:0:0:1".equals(ip) || "::1".equals(ip)) {
            return "127.0.0.1";
        }
        return ip;
    }

    private String truncate(String detail) {
        if (detail == null) {
            return null;
        }
        return detail.length() > MAX_DETAIL_LENGTH ? detail.substring(0, MAX_DETAIL_LENGTH) : detail;
    }
}
