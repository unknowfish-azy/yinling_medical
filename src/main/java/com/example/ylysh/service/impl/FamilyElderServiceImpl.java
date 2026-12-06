package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.common.TextEncodingUtils;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.FamilyElder;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.mapper.FamilyElderMapper;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class FamilyElderServiceImpl extends ServiceImpl<FamilyElderMapper, FamilyElder>
        implements FamilyElderService {

    /** 解绑冷静期：24 小时内可撤销 */
    private static final long UNBIND_COOL_HOURS = 24;
    private static final int MAX_PRIORITY = 5;

    private final ElderService elderService;
    private final FamilyUserService familyUserService;

    @Override
    public List<Long> elderIdsOf(Long userId) {
        if (userId == null) {
            return List.of();
        }
        return list(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getUserId, userId)
                .eq(FamilyElder::getStatus, FamilyElder.STATUS_ACTIVE))
                .stream()
                .map(FamilyElder::getElderId)
                .distinct()
                .toList();
    }

    @Override
    public List<Long> userIdsOfElder(Long elderId) {
        if (elderId == null) {
            return List.of();
        }
        return list(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getElderId, elderId)
                .eq(FamilyElder::getStatus, FamilyElder.STATUS_ACTIVE))
                .stream()
                .map(FamilyElder::getUserId)
                .distinct()
                .toList();
    }

    @Override
    public List<Elder> eldersOf(Long userId) {
        List<Long> elderIds = elderIdsOf(userId);
        if (elderIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<Elder> elders = elderService.listByIds(elderIds);
        elders.sort(Comparator.comparing(Elder::getId));
        return elders;
    }

    @Override
    public boolean bind(Long userId, Long elderId, String relation) {
        if (bindingOf(userId, elderId) != null) {
            return false;
        }
        boolean first = activeMembers(elderId).isEmpty();
        FamilyElder binding = new FamilyElder();
        binding.setUserId(userId);
        binding.setElderId(elderId);
        binding.setRelation(normalizeRelation(relation));
        binding.setRole(first ? FamilyElder.ROLE_PRIMARY : FamilyElder.ROLE_MEMBER);
        binding.setStatus(FamilyElder.STATUS_ACTIVE);
        binding.setPriority(first ? 1 : nextPriority(elderId));
        binding.setOnDuty(0);
        binding.setConfirmedAt(LocalDateTime.now());
        binding.setCreatedAt(LocalDateTime.now());
        binding.setUpdatedAt(LocalDateTime.now());
        return save(binding);
    }

    @Override
    public boolean unbind(Long userId, Long elderId) {
        return remove(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getUserId, userId)
                .eq(FamilyElder::getElderId, elderId));
    }

    @Override
    public BindOutcome bindByCode(Long userId, String bindCode, String relation) {
        if (!StringUtils.hasText(bindCode)) {
            return new BindOutcome("INVALID", "请输入老人出示的绑定码", null, null);
        }
        Elder elder = elderService.lambdaQuery()
                .eq(Elder::getBindCode, bindCode.trim())
                .last("LIMIT 1")
                .one();
        if (elder == null) {
            return new BindOutcome("INVALID", "绑定码不正确，请向老人或社区确认", null, null);
        }

        FamilyElder existing = bindingOf(userId, elder.getId());
        if (existing != null) {
            if (FamilyElder.STATUS_ACTIVE.equals(existing.getStatus())) {
                return new BindOutcome("ALREADY", "您已绑定该老人", elder.getId(), elder.getName());
            }
            if (FamilyElder.STATUS_PENDING.equals(existing.getStatus())) {
                return new BindOutcome("WAITING", "申请已提交，等待主联系人确认", elder.getId(), elder.getName());
            }
            // 冷静期内重新申请：视为撤销解绑
            existing.setStatus(FamilyElder.STATUS_ACTIVE);
            existing.setUnbindEffectiveAt(null);
            existing.setUpdatedAt(LocalDateTime.now());
            updateById(existing);
            return new BindOutcome("REACTIVATED", "已撤销解绑，绑定关系恢复", elder.getId(), elder.getName());
        }

        List<FamilyElder> actives = activeMembers(elder.getId());
        FamilyElder binding = new FamilyElder();
        binding.setUserId(userId);
        binding.setElderId(elder.getId());
        binding.setRelation(normalizeRelation(relation));
        binding.setCreatedAt(LocalDateTime.now());
        binding.setUpdatedAt(LocalDateTime.now());
        binding.setInvitedBy(userId);
        if (actives.isEmpty()) {
            // 第一位绑定者成为主联系人
            binding.setRole(FamilyElder.ROLE_PRIMARY);
            binding.setStatus(FamilyElder.STATUS_ACTIVE);
            binding.setPriority(1);
            binding.setOnDuty(1);
            binding.setConfirmedAt(LocalDateTime.now());
            save(binding);
            return new BindOutcome("PRIMARY", "已绑定并成为该老人的主联系人", elder.getId(), elder.getName());
        }
        // 已有家属：必须由主联系人确认，避免任何人凭码即可查看老人隐私
        binding.setRole(FamilyElder.ROLE_MEMBER);
        binding.setStatus(FamilyElder.STATUS_PENDING);
        binding.setPriority(nextPriority(elder.getId()));
        binding.setOnDuty(0);
        save(binding);
        return new BindOutcome("PENDING", "申请已提交，等待主联系人确认后即可查看", elder.getId(), elder.getName());
    }

    @Override
    public FamilyElder bindingOf(Long userId, Long elderId) {
        if (userId == null || elderId == null) {
            return null;
        }
        return getOne(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getUserId, userId)
                .eq(FamilyElder::getElderId, elderId)
                .last("LIMIT 1"));
    }

    @Override
    public boolean isPrimary(Long userId, Long elderId) {
        FamilyElder binding = bindingOf(userId, elderId);
        return binding != null
                && FamilyElder.STATUS_ACTIVE.equals(binding.getStatus())
                && FamilyElder.ROLE_PRIMARY.equals(binding.getRole());
    }

    @Override
    public boolean canWrite(Long userId, Long elderId) {
        FamilyElder binding = bindingOf(userId, elderId);
        return binding != null
                && FamilyElder.STATUS_ACTIVE.equals(binding.getStatus())
                && !FamilyElder.ROLE_VIEWER.equals(binding.getRole());
    }

    @Override
    public List<Map<String, Object>> memberViews(Long elderId) {
        List<FamilyElder> bindings = list(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getElderId, elderId)
                .orderByAsc(FamilyElder::getPriority)
                .orderByAsc(FamilyElder::getId));
        List<Map<String, Object>> views = new ArrayList<>();
        for (FamilyElder binding : bindings) {
            FamilyUser user = familyUserService.getById(binding.getUserId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", binding.getUserId());
            item.put("nickname", user == null ? "家属" : displayName(user));
            item.put("phone", user == null ? "" : maskPhone(user.getPhone()));
            item.put("relation", TextEncodingUtils.sanitize(binding.getRelation(), "家属"));
            item.put("role", binding.getRole());
            item.put("status", binding.getStatus());
            item.put("priority", binding.getPriority());
            item.put("onDuty", Integer.valueOf(1).equals(binding.getOnDuty()));
            item.put("joinedAt", binding.getCreatedAt());
            item.put("unbindEffectiveAt", binding.getUnbindEffectiveAt());
            views.add(item);
        }
        return views;
    }

    @Override
    public List<Map<String, Object>> pendingViews(Long elderId) {
        return memberViews(elderId).stream()
                .filter(item -> FamilyElder.STATUS_PENDING.equals(item.get("status")))
                .toList();
    }

    @Override
    public boolean approve(Long operatorId, Long elderId, Long targetUserId) {
        if (!isPrimary(operatorId, elderId)) {
            return false;
        }
        FamilyElder binding = bindingOf(targetUserId, elderId);
        if (binding == null || !FamilyElder.STATUS_PENDING.equals(binding.getStatus())) {
            return false;
        }
        binding.setStatus(FamilyElder.STATUS_ACTIVE);
        binding.setInvitedBy(operatorId);
        binding.setConfirmedAt(LocalDateTime.now());
        binding.setUpdatedAt(LocalDateTime.now());
        return updateById(binding);
    }

    @Override
    public boolean reject(Long operatorId, Long elderId, Long targetUserId) {
        if (!isPrimary(operatorId, elderId)) {
            return false;
        }
        return remove(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getUserId, targetUserId)
                .eq(FamilyElder::getElderId, elderId)
                .eq(FamilyElder::getStatus, FamilyElder.STATUS_PENDING));
    }

    @Override
    public boolean requestUnbind(Long userId, Long elderId) {
        FamilyElder binding = bindingOf(userId, elderId);
        if (binding == null || !FamilyElder.STATUS_ACTIVE.equals(binding.getStatus())) {
            return false;
        }
        // 主联系人不能直接退出，需先把主联系人转给其他成员，避免老人无人负责
        if (FamilyElder.ROLE_PRIMARY.equals(binding.getRole()) && activeMembers(elderId).size() > 1) {
            return false;
        }
        binding.setStatus(FamilyElder.STATUS_UNBINDING);
        binding.setUnbindEffectiveAt(LocalDateTime.now().plusHours(UNBIND_COOL_HOURS));
        binding.setUpdatedAt(LocalDateTime.now());
        return updateById(binding);
    }

    @Override
    public boolean cancelUnbind(Long userId, Long elderId) {
        FamilyElder binding = bindingOf(userId, elderId);
        if (binding == null || !FamilyElder.STATUS_UNBINDING.equals(binding.getStatus())) {
            return false;
        }
        binding.setStatus(FamilyElder.STATUS_ACTIVE);
        binding.setUnbindEffectiveAt(null);
        binding.setUpdatedAt(LocalDateTime.now());
        return updateById(binding);
    }

    @Override
    public boolean removeMember(Long operatorId, Long elderId, Long targetUserId) {
        if (!isPrimary(operatorId, elderId) || operatorId.equals(targetUserId)) {
            return false;
        }
        return remove(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getUserId, targetUserId)
                .eq(FamilyElder::getElderId, elderId));
    }

    @Override
    public boolean transferPrimary(Long operatorId, Long elderId, Long targetUserId) {
        if (!isPrimary(operatorId, elderId)) {
            return false;
        }
        FamilyElder target = bindingOf(targetUserId, elderId);
        if (target == null || !FamilyElder.STATUS_ACTIVE.equals(target.getStatus())) {
            return false;
        }
        FamilyElder current = bindingOf(operatorId, elderId);
        current.setRole(FamilyElder.ROLE_MEMBER);
        current.setPriority(Math.min(MAX_PRIORITY, nextPriority(elderId)));
        current.setUpdatedAt(LocalDateTime.now());
        updateById(current);

        target.setRole(FamilyElder.ROLE_PRIMARY);
        target.setPriority(1);
        target.setOnDuty(1);
        target.setUpdatedAt(LocalDateTime.now());
        return updateById(target);
    }

    @Override
    public boolean updateMember(Long operatorId, Long elderId, Long targetUserId,
                                String role, Integer priority, Boolean onDuty) {
        if (!isPrimary(operatorId, elderId)) {
            return false;
        }
        FamilyElder binding = bindingOf(targetUserId, elderId);
        if (binding == null || !FamilyElder.STATUS_ACTIVE.equals(binding.getStatus())) {
            return false;
        }
        if (FamilyElder.ROLE_MEMBER.equals(role) || FamilyElder.ROLE_VIEWER.equals(role)) {
            binding.setRole(role);
        }
        if (priority != null) {
            binding.setPriority(Math.min(MAX_PRIORITY, Math.max(1, priority)));
        }
        if (onDuty != null) {
            binding.setOnDuty(onDuty ? 1 : 0);
        }
        binding.setUpdatedAt(LocalDateTime.now());
        return updateById(binding);
    }

    @Override
    public int purgeExpiredUnbind() {
        return baseMapper.delete(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getStatus, FamilyElder.STATUS_UNBINDING)
                .le(FamilyElder::getUnbindEffectiveAt, LocalDateTime.now()));
    }

    @Override
    public List<Long> contactUserIds(Long elderId, int limit) {
        List<FamilyElder> members = activeMembers(elderId);
        members.sort(Comparator
                .comparing((FamilyElder item) -> Integer.valueOf(1).equals(item.getOnDuty()) ? 0 : 1)
                .thenComparing(item -> item.getPriority() == null ? MAX_PRIORITY : item.getPriority())
                .thenComparing(FamilyElder::getId));
        return members.stream()
                .limit(Math.max(1, limit))
                .map(FamilyElder::getUserId)
                .toList();
    }

    private List<FamilyElder> activeMembers(Long elderId) {
        return list(Wrappers.<FamilyElder>lambdaQuery()
                .eq(FamilyElder::getElderId, elderId)
                .eq(FamilyElder::getStatus, FamilyElder.STATUS_ACTIVE));
    }

    private int nextPriority(Long elderId) {
        int max = activeMembers(elderId).stream()
                .map(item -> item.getPriority() == null ? 1 : item.getPriority())
                .max(Integer::compareTo)
                .orElse(0);
        return Math.min(MAX_PRIORITY, Math.max(2, max + 1));
    }

    private String normalizeRelation(String relation) {
        // 绑定/邀请入口统一做编码兜底：??、？？、替换符等脏值回退为「家属」
        return TextEncodingUtils.sanitize(relation, "家属");
    }

    private String displayName(FamilyUser user) {
        return TextEncodingUtils.sanitize(user.getNickname(), user.getUsername());
    }

    private String maskPhone(String phone) {
        if (!StringUtils.hasText(phone) || phone.length() < 7) {
            return phone == null ? "" : phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
