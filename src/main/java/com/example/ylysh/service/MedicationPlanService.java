package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.MedicationPlan;

import java.util.List;

/**
 * 用药计划服务。save / list / updateById 由 IService 提供。
 */
public interface MedicationPlanService extends IService<MedicationPlan> {

    /**
     * 查询某位老人的用药计划，elderId 为空时返回全部启用记录。
     */
    List<MedicationPlan> listByElderId(Long elderId);

    /**
     * 查询一组老人的用药计划（家属端按绑定关系过滤）。
     */
    List<MedicationPlan> listByElderIds(List<Long> elderIds);
}
