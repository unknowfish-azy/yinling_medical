package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.MedicationPlan;

import java.util.List;

/**
 * 用药计划服务。save / list / updateById 由 IService 提供。
 */
public interface MedicationPlanService extends IService<MedicationPlan> {

    /**
     * 创建计划：同一老人 + 同一归一化药名 + 同一提醒时间只保留一条启用计划。
     * 页面、语音、智能体、MCP 都必须走这里，避免不同入口重复写入。
     */
    CreateResult createIfAbsent(MedicationPlan plan);

    /**
     * 查询某位老人的用药计划，elderId 为空时返回全部启用记录。
     */
    List<MedicationPlan> listByElderId(Long elderId);

    /**
     * 查询一组老人的用药计划（家属端按绑定关系过滤）。
     */
    List<MedicationPlan> listByElderIds(List<Long> elderIds);

    /**
     * @param created 是否新建；false 表示命中已有计划
     * @param plan    新建的计划或命中的已有计划
     */
    record CreateResult(boolean created, MedicationPlan plan) {
    }
}
