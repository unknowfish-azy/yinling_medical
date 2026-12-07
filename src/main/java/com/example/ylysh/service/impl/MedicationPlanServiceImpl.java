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
import com.example.ylysh.service.DoseCheckService;
import com.example.ylysh.service.DoseRules;
import com.example.ylysh.service.DrugKnowledgeService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.MedicationPlanVersionDiff;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class MedicationPlanServiceImpl extends ServiceImpl<MedicationPlanMapper, MedicationPlan>
        implements MedicationPlanService {

    /** 同一老人的创建串行化，避免两个请求同时通过重复校验 */
    private final ConcurrentHashMap<Long, Object> createLocks = new ConcurrentHashMap<>();

    private final MedicationPlanVersionMapper versionMapper;
    private final ObjectMapper objectMapper;
    /** 懒加载，避免与 DoseCheckService 形成构造器循环依赖 */
    private final ObjectProvider<DoseCheckService> doseCheckServiceProvider;
    private final DrugKnowledgeService drugKnowledgeService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CreateResult createIfAbsent(MedicationPlan plan) {
        MedicationPlanDuplicates.validate(plan);
        plan.setMedicineName(plan.getMedicineName().trim());
        if (plan.getDosage() != null) {
            plan.setDosage(plan.getDosage().trim());
        }
        // 安全门：新建一律进入「待核方」，禁止直接启用；先做剂量与药品目录校验。
        // 智能体工具请求 enabled 也会被改写，confirm=true 不能替代权限与复核。
        Integer requestedStatus = plan.getStatus();
        boolean withdrawRequested = requestedStatus != null
                && (requestedStatus == MedicationPlan.STATUS_DISABLED
                    || requestedStatus == MedicationPlan.STATUS_REJECTED);
        if (!withdrawRequested) {
            plan.setStatus(MedicationPlan.STATUS_PENDING_REVIEW);
            markSafetyCheck(plan, safetyCheck(plan.getElderId(),
                    plan.getMedicineName(), plan.getDosage()));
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

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MedicationPlan review(Long planId, Long reviewerId, boolean approve, String opinion) {
        MedicationPlan plan = getById(planId);
        if (plan == null) {
            throw new IllegalArgumentException("用药计划不存在：" + planId);
        }
        if (plan.getStatus() == null || plan.getStatus() != MedicationPlan.STATUS_PENDING_REVIEW) {
            throw new IllegalStateException("仅「待核方」计划可复核，当前状态：" + plan.getStatus());
        }
        plan.setStatus(approve ? MedicationPlan.STATUS_APPROVED : MedicationPlan.STATUS_REJECTED);
        String text = "[复核:" + (reviewerId == null ? "unknown" : reviewerId) + "] "
                + (approve ? "通过" : "驳回")
                + (opinion == null || opinion.isBlank() ? "" : "：" + opinion);
        plan.setRemark(appendRemark(plan.getRemark(), text));
        if (!updateById(plan)) {
            throw new IllegalStateException("用药计划复核更新失败");
        }
        return getById(planId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MedicationPlan enable(Long planId, Long operatorId) {
        MedicationPlan plan = getById(planId);
        if (plan == null) {
            throw new IllegalArgumentException("用药计划不存在：" + planId);
        }
        if (plan.getStatus() == null || plan.getStatus() != MedicationPlan.STATUS_APPROVED) {
            throw new IllegalStateException("仅「已核方」计划可启用，当前状态：" + plan.getStatus());
        }
        plan.setStatus(MedicationPlan.STATUS_ENABLED);
        // 置空后由 updateById 写入生效时间，并清空失效时间
        plan.setEffectiveFrom(null);
        plan.setEffectiveTo(null);
        if (!updateById(plan)) {
            throw new IllegalStateException("用药计划启用失败");
        }
        log.info("用药计划已启用：planId={}, operatorId={}", planId, operatorId);
        return getById(planId);
    }

    /**
     * 创建/变更前的安全门：调用剂量校验（含药品目录）。服务不可用时显式返回 unknown，不默认放行。
     */
    private Map<String, Object> safetyCheck(Long elderId, String medicineName, String dosage) {
        DoseCheckService doseCheck = doseCheckServiceProvider.getIfAvailable();
        if (doseCheck == null) {
            return Map.of("level", DoseRules.UNKNOWN, "summary", "剂量校验服务不可用，需人工复核");
        }
        try {
            return doseCheck.brief(elderId, medicineName, dosage, null);
        } catch (Exception e) {
            log.warn("剂量校验异常，转为待核方：elderId={}, medicine={}, dosage={}",
                    elderId, medicineName, dosage, e);
            return Map.of("level", DoseRules.UNKNOWN, "summary", "剂量校验异常：" + e.getMessage());
        }
    }

    /** 把校验结论写入备注，便于复核人看到；明确冲突时确保停留在待核方。 */
    private void markSafetyCheck(MedicationPlan plan, Map<String, Object> result) {
        if (plan == null || result == null) {
            return;
        }
        String level = String.valueOf(result.getOrDefault("level", DoseRules.UNKNOWN));
        String summary = String.valueOf(result.getOrDefault("summary", ""));
        String text = "[安全校验] " + level + (summary.isBlank() ? "" : "：" + summary);
        plan.setRemark(appendRemark(plan.getRemark(), text));
        if (DoseRules.BLOCK.equalsIgnoreCase(level)) {
            plan.setStatus(MedicationPlan.STATUS_PENDING_REVIEW);
        }
    }

    private String appendRemark(String remark, String text) {
        return remark == null || remark.isBlank() ? text : remark + "\n" + text;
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