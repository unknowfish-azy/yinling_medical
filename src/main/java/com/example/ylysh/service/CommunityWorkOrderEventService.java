package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.CommunityWorkOrderEvent;

import java.util.List;

/**
 * 社区工单处理时间线：记录建单、接单、转派、升级、完成、家属确认等关键动作。
 */
public interface CommunityWorkOrderEventService extends IService<CommunityWorkOrderEvent> {

    /** 记录一条时间线事件，失败不影响主业务 */
    void record(Long orderId, String action, String actionLabel,
                Long operatorId, String operatorName, String operatorRole, String remark);

    /** 按发生时间正序返回工单时间线 */
    List<CommunityWorkOrderEvent> timeline(Long orderId);

    /** 批量查询多张工单的最新一条事件，用于列表展示最近进展 */
    List<CommunityWorkOrderEvent> latestByOrderIds(List<Long> orderIds);
}
