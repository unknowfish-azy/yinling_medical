package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.mapper.MedicationPlanMapper;
import com.example.ylysh.service.MedicationPlanService;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class MedicationPlanServiceImpl extends ServiceImpl<MedicationPlanMapper, MedicationPlan>
        implements MedicationPlanService {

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
