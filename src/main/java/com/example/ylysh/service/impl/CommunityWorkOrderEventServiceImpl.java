package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.CommunityWorkOrderEvent;
import com.example.ylysh.mapper.CommunityWorkOrderEventMapper;
import com.example.ylysh.service.CommunityWorkOrderEventService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Slf4j
@Service
public class CommunityWorkOrderEventServiceImpl
        extends ServiceImpl<CommunityWorkOrderEventMapper, CommunityWorkOrderEvent>
        implements CommunityWorkOrderEventService {

    @Override
    public void record(Long orderId, String action, String actionLabel,
                       Long operatorId, String operatorName, String operatorRole, String remark) {
        if (orderId == null) {
            return;
        }
        try {
            CommunityWorkOrderEvent event = new CommunityWorkOrderEvent();
            event.setOrderId(orderId);
            event.setAction(action);
            event.setActionLabel(actionLabel);
            event.setOperatorId(operatorId);
            event.setOperatorName(operatorName);
            event.setOperatorRole(operatorRole == null ? "system" : operatorRole);
            event.setRemark(remark);
            event.setCreatedAt(LocalDateTime.now());
            save(event);
        } catch (Exception e) {
            // 时间线写入失败不能阻断工单主流程
            log.warn("工单 {} 时间线写入失败：{}", orderId, e.getMessage());
        }
    }

    @Override
    public List<CommunityWorkOrderEvent> timeline(Long orderId) {
        if (orderId == null) {
            return List.of();
        }
        return list(Wrappers.<CommunityWorkOrderEvent>lambdaQuery()
                .eq(CommunityWorkOrderEvent::getOrderId, orderId)
                .orderByAsc(CommunityWorkOrderEvent::getCreatedAt)
                .orderByAsc(CommunityWorkOrderEvent::getId));
    }

    @Override
    public List<CommunityWorkOrderEvent> latestByOrderIds(List<Long> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return List.of();
        }
        List<CommunityWorkOrderEvent> events = list(Wrappers.<CommunityWorkOrderEvent>lambdaQuery()
                .in(CommunityWorkOrderEvent::getOrderId, orderIds)
                .orderByDesc(CommunityWorkOrderEvent::getCreatedAt)
                .orderByDesc(CommunityWorkOrderEvent::getId));
        List<CommunityWorkOrderEvent> latest = new ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (CommunityWorkOrderEvent event : events) {
            if (!seen.add(event.getOrderId())) {
                continue;
            }
            latest.add(event);
        }
        latest.sort(Comparator.comparing(CommunityWorkOrderEvent::getId));
        return latest;
    }
}
