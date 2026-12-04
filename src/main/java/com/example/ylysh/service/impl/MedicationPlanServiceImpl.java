package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.mapper.MedicationPlanMapper;
import com.example.ylysh.service.MedicationPlanDuplicates;
import com.example.ylysh.service.MedicationPlanService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class MedicationPlanServiceImpl extends ServiceImpl<MedicationPlanMapper, MedicationPlan>
        implements MedicationPlanService {

    /** 同一老人的创建串行化，避免两个请求同时通过重复校验 */
    private final ConcurrentHashMap<Long, Object> createLocks = new ConcurrentHashMap<>();

    @Override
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
            plan.setCreatedAt(now);
            plan.setUpdatedAt(now);
            if (!save(plan)) {
                throw new IllegalStateException("用药计划保存失败");
            }
            return new CreateResult(true, plan);
        }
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
}
