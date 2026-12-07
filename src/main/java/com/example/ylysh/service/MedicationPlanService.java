package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.MedicationPlanVersion;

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
     * 查询某个计划的历史版本，按版本号倒序。
     */
    List<MedicationPlanVersion> versions(Long planId);

    /**
     * 查询指定版本；不存在返回 null。
     */
    MedicationPlanVersion version(Long planId, int version);

    /**
     * 对比两个历史版本，返回可读的字段变化。
     *
     * @throws IllegalArgumentException 任一版本不存在
     */
    VersionComparison compareVersions(Long planId, int fromVersion, int toVersion);

    /**
     * @param created 是否新建；false 表示命中已有计划
     * @param plan    新建的计划或命中的已有计划
     */
    /**
     * 专业复核：通过则进入「已核方」，驳回则进入「驳回」。仅专业角色可调用（由控制器校验）。
     */
    MedicationPlan review(Long planId, Long reviewerId, boolean approve, String opinion);

    /**
     * 启用计划。只有当前状态为「已核方」时才允许启用，否则拒绝；返回启用后的计划。
     */
    MedicationPlan enable(Long planId, Long operatorId);

    record CreateResult(boolean created, MedicationPlan plan) {
    }

    record VersionComparison(Long planId, MedicationPlanVersion from, MedicationPlanVersion to,
                             List<MedicationPlanVersionDiff.Change> changes) {
    }
}
