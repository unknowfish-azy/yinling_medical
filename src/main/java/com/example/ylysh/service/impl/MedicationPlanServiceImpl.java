package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.MedicationPlanVersion;
import com.example.ylysh.mapper.MedicationPlanMapper;
import com.example.ylysh.mapper.MedicationPlanVersionMapper;
import com.example.ylysh.service.MedicationPlanDuplicates;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.MedicationPlanVersionDiff;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
public class MedicationPlanServiceImpl extends ServiceImpl<MedicationPlanMapper, MedicationPlan>
        implements MedicationPlanService {

    /** 同一老人的创建串行化，避免两个请求同时通过重复校验 */
    private final ConcurrentHashMap<Long, Object> createLocks = new ConcurrentHashMap<>();

    private final MedicationPlanVersionMapper versionMapper;
    private final ObjectMapper objectMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CreateResult createIfAbsent(MedicationPlan plan) {
        MedicationPlanDuplicates.validate(plan);
        plan.setMedicineName(plan.getMedicineName().trim());
        if (plan.getDosage() != null) {
            plan.setDosage(plan.getDosage().trim());
        }
        if (plan.getStatus() == null) {
            plan.setStatus(MedicationPlan.STATUS_ENABLED);
        }
        if (plan.getUnitsPerDose() == null) {
            plan.setUnitsPerDose(1);
        }

        Object lock = createLocks.computeIfAbsent(plan.getElderId(), key -> new Object());
        synchronized (lock) {
            List<MedicationPlan> activePlans = list(Wrappers.<MedicationPlan>lambdaQuery()
                    .eq(MedicationPlan::getElderId, plan.getElderId())
                    .eq(MedicationPlan::getStatus, MedicationPlan.STATUS_ENABLED));
            Optional<MedicationPlan> duplicate = MedicationPlanDuplicates.findActiveDuplicate(activePlans, plan);
            if (duplicate.isPresent()) {
                return new CreateResult(false, duplicate.get());
            }
            LocalDateTime now = LocalDateTime.now();
            plan.setVersion(1);
            plan.setEffectiveFrom(now);
            plan.setCreatedAt(now);
            plan.setUpdatedAt(now);
            if (!save(plan)) {
                throw new IllegalStateException("用药计划保存失败");
            }
            recordVersion(plan, "CREATE", null, "新建用药计划");
            return new CreateResult(true, plan);
        }
    }

    /**
     * 所有经 IService 的更新都会走这里：先取变更前快照，递增版本号，再取变更后快照写入历史表。
     * 部分字段更新（其余字段为 null）同样适用，因为 MyBatis-Plus 只更新非空字段。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateById(MedicationPlan plan) {
        if (plan == null || plan.getId() == null) {
            return super.updateById(plan);
        }
        MedicationPlan before = getById(plan.getId());
        if (before == null) {
            return super.updateById(plan);
        }

        LocalDateTime now = LocalDateTime.now();
        boolean statusChanged = plan.getStatus() != null
                && !Objects.equals(before.getStatus(), plan.getStatus());
        int nextVersion = before.getVersion() == null ? 1 : before.getVersion() + 1;
        plan.setVersion(nextVersion);
        if (plan.getUpdatedAt() == null) {
            plan.setUpdatedAt(now);
        }
        if (statusChanged && MedicationPlan.STATUS_DISABLED == plan.getStatus()
                && plan.getEffectiveTo() == null) {
            plan.setEffectiveTo(now);
        }
        if (statusChanged && MedicationPlan.STATUS_ENABLED == plan.getStatus()
                && plan.getEffectiveFrom() == null) {
            plan.setEffectiveFrom(now);
        }

        if (!super.updateById(plan)) {
            return false;
        }
        // updateById 默认忽略 null 字段，重新启用时需显式清空失效时间
        if (statusChanged && MedicationPlan.STATUS_ENABLED == plan.getStatus()) {
            update(Wrappers.<MedicationPlan>lambdaUpdate()
                    .eq(MedicationPlan::getId, plan.getId())
                    .set(MedicationPlan::getEffectiveTo, null));
        }

        MedicationPlan after = getById(plan.getId());
        String changeType = statusChanged
                ? (MedicationPlan.STATUS_ENABLED == after.getStatus() ? "ENABLE" : "DISABLE")
                : "UPDATE";
        recordVersion(after, changeType, before, reasonOf(changeType));
        return true;
    }

    @Override
    public List<MedicationPlan> listByElderId(Long elderId) {
        LambdaQueryWrapper<MedicationPlan> wrapper = Wrappers.<MedicationPlan>lambdaQuery()
                .eq(elderId != null, MedicationPlan::getElderId, elderId)
                .orderByAsc(MedicationPlan::getRemindTime);
        return list(wrapper);
    }

    @Override
    public List<MedicationPlan> listByElderIds(List<Long> elderIds) {
        if (elderIds == null || elderIds.isEmpty()) {
            return List.of();
        }
        return list(Wrappers.<MedicationPlan>lambdaQuery()
                .in(MedicationPlan::getElderId, elderIds)
                .orderByAsc(MedicationPlan::getRemindTime));
    }

    @Override
    public List<MedicationPlanVersion> versions(Long planId) {
        if (planId == null) {
            return List.of();
        }
        return versionMapper.selectList(Wrappers.<MedicationPlanVersion>lambdaQuery()
                .eq(MedicationPlanVersion::getPlanId, planId)
                .orderByDesc(MedicationPlanVersion::getVersion));
    }

    @Override
    public MedicationPlanVersion version(Long planId, int version) {
        if (planId == null) {
            return null;
        }
        return versionMapper.selectOne(Wrappers.<MedicationPlanVersion>lambdaQuery()
                .eq(MedicationPlanVersion::getPlanId, planId)
                .eq(MedicationPlanVersion::getVersion, version));
    }

    @Override
    public VersionComparison compareVersions(Long planId, int fromVersion, int toVersion) {
        MedicationPlanVersion from = version(planId, fromVersion);
        MedicationPlanVersion to = version(planId, toVersion);
        if (from == null || to == null) {
            throw new IllegalArgumentException("版本不存在：planId=" + planId
                    + "，from=" + fromVersion + "，to=" + toVersion);
        }
        return new VersionComparison(planId, from, to, MedicationPlanVersionDiff.compare(from, to));
    }

    private void recordVersion(MedicationPlan plan, String changeType,
                               MedicationPlan before, String reason) {
        if (plan == null || plan.getId() == null) {
            return;
        }
        MedicationPlanVersion row = new MedicationPlanVersion();
        row.setPlanId(plan.getId());
        row.setElderId(plan.getElderId());
        row.setVersion(plan.getVersion() == null ? 1 : plan.getVersion());
        row.setChangeType(changeType);
        row.setMedicineName(plan.getMedicineName());
        row.setDosage(plan.getDosage());
        row.setRemindTime(plan.getRemindTime());
        row.setStatus(plan.getStatus());
        row.setRemark(plan.getRemark());
        row.setStockQuantity(plan.getStockQuantity());
        row.setUnitsPerDose(plan.getUnitsPerDose() == null ? 1 : plan.getUnitsPerDose());
        row.setEffectiveFrom(plan.getEffectiveFrom());
        row.setEffectiveTo(plan.getEffectiveTo());

        List<MedicationPlanVersionDiff.Change> changes = before == null
                ? List.of() : MedicationPlanVersionDiff.compare(before, plan);
        row.setChangedFields(MedicationPlanVersionDiff.changedFields(changes));
        row.setBeforeJson(before == null ? null : snapshotJson(before));
        row.setAfterJson(snapshotJson(plan));
        row.setOperatorId(UserContext.getUserId());
        String role = UserContext.getRole();
        row.setOperatorRole(role == null || role.isBlank() ? "system" : role);
        row.setChangeReason(reason);
        row.setCreatedAt(LocalDateTime.now());
        versionMapper.insert(row);
    }

    private String snapshotJson(MedicationPlan plan) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("medicineName", plan.getMedicineName());
        snapshot.put("dosage", plan.getDosage());
        snapshot.put("remindTime", plan.getRemindTime() == null ? null : plan.getRemindTime().toString());
        snapshot.put("status", plan.getStatus());
        snapshot.put("remark", plan.getRemark());
        snapshot.put("stockQuantity", plan.getStockQuantity());
        snapshot.put("unitsPerDose", plan.getUnitsPerDose());
        snapshot.put("effectiveFrom", plan.getEffectiveFrom() == null
                ? null : plan.getEffectiveFrom().toString());
        snapshot.put("effectiveTo", plan.getEffectiveTo() == null
                ? null : plan.getEffectiveTo().toString());
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            return "{}";
        }
    }

    private String reasonOf(String changeType) {
        return switch (changeType) {
            case "ENABLE" -> "启用用药计划";
            case "DISABLE" -> "停用用药计划";
            default -> "更新用药计划";
        };
    }
}