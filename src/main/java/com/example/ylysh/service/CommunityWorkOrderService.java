package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.CommunityWorkOrder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 社区工单：自动建单、自动派单、SLA 超时重派、接单/完成与看板统计。
 */
public interface CommunityWorkOrderService extends IService<CommunityWorkOrder> {

    /**
     * 创建工单并按来源自动派单：心率/漏服优先派社区医生，其余优先派网格员。
     *
     * @return 已落库的工单，派单结果包含处理人信息
     */
    CommunityWorkOrder createOrder(Long elderId, String elderName, String elderPhone,
                                   String source, String title, String content, String riskLevel);

    /**
     * 工单列表（带 SLA 剩余时间、超时标记与可操作标记）。
     *
     * @param status   0-待接单，1-处理中，2-已完成，3-已超时，null 为全部
     * @param onlyMine 是否只看当前登录人
     * @param elderIds 当前社区可管辖的老人ID，空集合表示无权查看任何工单
     */
    List<Map<String, Object>> listVo(Integer status, boolean onlyMine, Long viewerId, List<Long> elderIds);

    /** 接单：仅处理人本人或未派单工单可接，返回 false 表示无权/状态不允许 */
    boolean accept(Long id, Long userId);

    /** 完成工单并记录处理结果 */
    boolean finish(Long id, Long userId, String remark);

    /** 社区看板：状态分布、今日新增/完成、平均响应与完成时长、超时数量 */
    Map<String, Object> dashboard(Long viewerId, List<Long> elderIds);

    /** 扫描超时未接单工单并自动重派，返回重派数量 */
    int redispatchOverdue();

    /** 指定时间段的工单指标：新建、完成、超时、平均接单/完成时长 */
    Map<String, Object> periodMetrics(LocalDateTime start, LocalDateTime end);
}
