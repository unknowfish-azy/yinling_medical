package com.example.ylysh.task;

import com.example.ylysh.service.CommunityWorkOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 社区工单 SLA 巡检。
 * <p>
 * 每 60 秒扫描一次：超过 SLA 时限仍未接单的工单自动标记为「已超时」，
 * 并重新派给同角色中负载最低的另一位工作人员，形成"自动升级重派"闭环。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CommunitySlaTask {

    private final CommunityWorkOrderService communityWorkOrderService;

    @Scheduled(fixedDelay = 60000)
    public void checkSla() {
        int redispatched = communityWorkOrderService.redispatchOverdue();
        if (redispatched > 0) {
            log.warn("SLA 巡检：{} 条工单超时并已自动重派", redispatched);
        }
    }
}
