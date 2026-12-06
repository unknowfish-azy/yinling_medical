package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CaregiverAuthorization;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.DataAccessLog;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.FamilyElder;
import com.example.ylysh.mapper.CaregiverAuthorizationMapper;
import com.example.ylysh.mapper.DataAccessLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 数据域授权判断与访问审计。
 * <p>
 * 规则优先级：
 * <ol>
 *   <li>管理员放行；老人只能访问自己的数据；</li>
 *   <li>存在显式授权时，以「老人 + 数据域 + 操作 + 有效期」为准；</li>
 *   <li>没有显式授权时，回退到角色默认能力（家属绑定 / 社区同社区 + 医生角色）。</li>
 * </ol>
 * 这样既能让新授权模型逐步接管，又不会在授权表为空时把现有正常业务全部锁死。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthorizationService {

    private static final Set<String> DOMAINS = Set.of(
            CaregiverAuthorization.DOMAIN_MEDICATION,
            CaregiverAuthorization.DOMAIN_RECORD,
            CaregiverAuthorization.DOMAIN_LOCATION,
            CaregiverAuthorization.DOMAIN_PHOTO,
            CaregiverAuthorization.DOMAIN_HEALTH,
            CaregiverAuthorization.DOMAIN_RISK);

    private final CaregiverAuthorizationMapper authorizationMapper;
    private final DataAccessLogMapper accessLogMapper;
    private final FamilyElderService familyElderService;
    private final CommunityUserService communityUserService;
    private final ElderService elderService;

    /** 只判断是否放行，不写审计；批量过滤列表时使用 */
    public boolean canAccess(Long actorId, String role, Long elderId, String domain, String action) {
        if (actorId == null || elderId == null) {
            return false;
        }
        String safeDomain = normalizeDomain(domain);
        String safeAction = normalizeAction(action);
        if (safeDomain == null || safeAction == null) {
            return false;
        }
        if (UserContext.ROLE_ADMIN.equalsIgnoreCase(role)) {
            return true;
        }
        if (UserContext.ROLE_ELDER.equalsIgnoreCase(role)) {
            return actorId.equals(elderId);
        }
        if (UserContext.ROLE_FAMILY.equalsIgnoreCase(role)) {
            return familyAllowed(actorId, elderId, safeDomain, safeAction);
        }
        if (UserContext.ROLE_COMMUNITY.equalsIgnoreCase(role)) {
            return communityAllowed(actorId, elderId, safeDomain, safeAction);
        }
        return false;
    }

    /** 判断并写访问审计；照片、位置、时间线等敏感读取统一走这里 */
    public boolean canAccessAndAudit(Long actorId, String role, Long elderId, String domain,
                                     String action, String resourceType, String resourceId) {
        boolean allowed = canAccess(actorId, role, elderId, domain, action);
        audit(role, actorId, elderId, domain, action, resourceType, resourceId, allowed,
                allowed ? "授权通过" : "未授权或授权已过期");
        return allowed;
    }

    /** 写访问审计；审计失败只告警，不影响主业务 */
    public void audit(String actorType, Long actorId, Long elderId, String domain, String action,
                      String resourceType, String resourceId, boolean allowed, String reason) {
        try {
            DataAccessLog entry = new DataAccessLog();
            entry.setActorType(actorType == null ? "UNKNOWN" : actorType.toUpperCase(Locale.ROOT));
            entry.setActorId(actorId);
            entry.setElderId(elderId);
            entry.setDataDomain(normalizeDomain(domain));
            entry.setAction(normalizeAction(action));
            entry.setResourceType(resourceType);
            entry.setResourceId(resourceId);
            entry.setDecision(allowed ? DataAccessLog.DECISION_ALLOW : DataAccessLog.DECISION_DENY);
            entry.setReason(reason);
            entry.setCreatedAt(LocalDateTime.now());
            accessLogMapper.insert(entry);
        } catch (RuntimeException e) {
            log.warn("数据访问审计写入失败：actor={}，elder={}，domain={}，原因={}",
                    actorId, elderId, domain, e.getMessage());
        }
    }

    /** 新增或延长一条授权；重复授权同一组合时更新有效期而不是插入重复行 */
    public CaregiverAuthorization grant(String granteeType, Long granteeId, Long elderId,
                                        String domain, String action,
                                        LocalDateTime validFrom, LocalDateTime validUntil,
                                        Long grantedBy, String remark) {
        String safeType = normalizeGranteeType(granteeType);
        String safeDomain = normalizeDomain(domain);
        String safeAction = normalizeAction(action);
        if (safeType == null || granteeId == null || elderId == null
                || safeDomain == null || safeAction == null) {
            throw new IllegalArgumentException("授权参数不完整");
        }
        List<CaregiverAuthorization> existing = queryGrants(safeType, granteeId, elderId, safeDomain);
        CaregiverAuthorization match = existing.stream()
                .filter(item -> safeAction.equals(item.getAction()))
                .findFirst()
                .orElse(null);
        if (match != null) {
            match.setStatus(CaregiverAuthorization.STATUS_ACTIVE);
            match.setValidFrom(validFrom == null ? LocalDateTime.now() : validFrom);
            match.setValidUntil(validUntil);
            match.setGrantedBy(grantedBy);
            match.setRemark(remark);
            match.setUpdatedAt(LocalDateTime.now());
            authorizationMapper.updateById(match);
            return match;
        }
        CaregiverAuthorization grant = new CaregiverAuthorization();
        grant.setGranteeType(safeType);
        grant.setGranteeId(granteeId);
        grant.setElderId(elderId);
        grant.setDataDomain(safeDomain);
        grant.setAction(safeAction);
        grant.setValidFrom(validFrom == null ? LocalDateTime.now() : validFrom);
        grant.setValidUntil(validUntil);
        grant.setGrantedBy(grantedBy);
        grant.setStatus(CaregiverAuthorization.STATUS_ACTIVE);
        grant.setRemark(remark);
        grant.setCreatedAt(LocalDateTime.now());
        grant.setUpdatedAt(LocalDateTime.now());
        authorizationMapper.insert(grant);
        return grant;
    }

    /** 撤销授权：保留历史行，状态置为 REVOKED */
    public boolean revoke(Long authorizationId) {
        if (authorizationId == null) {
            return false;
        }
        CaregiverAuthorization update = new CaregiverAuthorization();
        update.setStatus(CaregiverAuthorization.STATUS_REVOKED);
        update.setUpdatedAt(LocalDateTime.now());
        return authorizationMapper.update(update, new UpdateWrapper<CaregiverAuthorization>()
                .eq("id", authorizationId)
                .eq("status", CaregiverAuthorization.STATUS_ACTIVE)) > 0;
    }

    /** 某人在某老人上的全部生效授权，供管理页与测试核对 */
    public List<CaregiverAuthorization> activeGrants(String granteeType, Long granteeId, Long elderId) {
        String safeType = normalizeGranteeType(granteeType);
        if (safeType == null || granteeId == null || elderId == null) {
            return List.of();
        }
        return authorizationMapper.selectList(new QueryWrapper<CaregiverAuthorization>()
                .eq("grantee_type", safeType)
                .eq("grantee_id", granteeId)
                .eq("elder_id", elderId)
                .eq("status", CaregiverAuthorization.STATUS_ACTIVE)
                .orderByDesc("id"));
    }

    private boolean familyAllowed(Long userId, Long elderId, String domain, String action) {
        FamilyElder binding = familyElderService.bindingOf(userId, elderId);
        if (binding == null || !FamilyElder.STATUS_ACTIVE.equals(binding.getStatus())) {
            return false;
        }
        List<CaregiverAuthorization> grants = queryGrants(
                CaregiverAuthorization.TYPE_FAMILY, userId, elderId, domain);
        if (!grants.isEmpty()) {
            return hasValidGrant(grants, domain, action);
        }
        if (CaregiverAuthorization.ACTION_WRITE.equals(action)) {
            return !FamilyElder.ROLE_VIEWER.equals(binding.getRole())
                    && (CaregiverAuthorization.DOMAIN_MEDICATION.equals(domain)
                    || CaregiverAuthorization.DOMAIN_RECORD.equals(domain));
        }
        // 只读读取：绑定生效即可；照片、位置同样走审计
        return true;
    }

    private boolean communityAllowed(Long userId, Long elderId, String domain, String action) {
        CommunityUser user = communityUserService.getById(userId);
        Elder elder = elderService.getById(elderId);
        if (user == null || elder == null
                || !StringUtils.hasText(user.getCommunity())
                || !user.getCommunity().equals(elder.getCommunity())) {
            return false;
        }
        List<CaregiverAuthorization> grants = queryGrants(
                CaregiverAuthorization.TYPE_COMMUNITY, userId, elderId, domain);
        if (!grants.isEmpty()) {
            return hasValidGrant(grants, domain, action);
        }
        if (!CaregiverAuthorization.ACTION_READ.equals(action)) {
            return false;
        }
        // 风险看板是社区默认职责；位置、照片属于敏感数据，必须显式授权
        if (CaregiverAuthorization.DOMAIN_RISK.equals(domain)) {
            return true;
        }
        if (CaregiverAuthorization.DOMAIN_LOCATION.equals(domain)
                || CaregiverAuthorization.DOMAIN_PHOTO.equals(domain)) {
            return false;
        }
        boolean medicalRole = "doctor".equals(user.getRole()) || "admin".equals(user.getRole());
        return medicalRole && (CaregiverAuthorization.DOMAIN_MEDICATION.equals(domain)
                || CaregiverAuthorization.DOMAIN_HEALTH.equals(domain)
                || CaregiverAuthorization.DOMAIN_RECORD.equals(domain));
    }

    private List<CaregiverAuthorization> queryGrants(String granteeType, Long granteeId,
                                                     Long elderId, String domain) {
        return authorizationMapper.selectList(new QueryWrapper<CaregiverAuthorization>()
                .eq("grantee_type", granteeType)
                .eq("grantee_id", granteeId)
                .eq("elder_id", elderId)
                .eq("data_domain", domain)
                .eq("status", CaregiverAuthorization.STATUS_ACTIVE));
    }

    private boolean hasValidGrant(List<CaregiverAuthorization> grants, String domain, String action) {
        LocalDateTime now = LocalDateTime.now();
        return grants.stream()
                .filter(item -> domain.equals(item.getDataDomain()))
                .filter(item -> action.equals(item.getAction()))
                .anyMatch(item -> {
                    if (item.getValidFrom() != null && item.getValidFrom().isAfter(now)) {
                        return false;
                    }
                    return item.getValidUntil() == null || item.getValidUntil().isAfter(now);
                });
    }

    private static String normalizeGranteeType(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String upper = value.trim().toUpperCase(Locale.ROOT);
        return CaregiverAuthorization.TYPE_FAMILY.equals(upper)
                || CaregiverAuthorization.TYPE_COMMUNITY.equals(upper) ? upper : null;
    }

    private static String normalizeDomain(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String upper = value.trim().toUpperCase(Locale.ROOT);
        return DOMAINS.contains(upper) ? upper : null;
    }

    private static String normalizeAction(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String upper = value.trim().toUpperCase(Locale.ROOT);
        return CaregiverAuthorization.ACTION_READ.equals(upper)
                || CaregiverAuthorization.ACTION_WRITE.equals(upper) ? upper : null;
    }
}