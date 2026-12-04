package com.example.ylysh.task;

import com.example.ylysh.service.AgentCareTaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 照护任务巡检：每 15 分钟检查即将到期与已逾期的任务，
 * 到期前 1 小时提醒家属，逾期 2 小时升级为紧急提醒。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentCareTaskTask {

    private final AgentCareTaskService taskService;

    @Scheduled(cron = "0 */15 * * * ?")
    @SchedulerLock(name = "agentCareTaskScan", lockAtMostFor = "PT10M")
    public void scan() {
        try {
            Map<String, Object> result = taskService.scan();
            if (((Number) result.getOrDefault("reminded", 0)).intValue() > 0
                    || ((Number) result.getOrDefault("escalated", 0)).intValue() > 0) {
                log.info("照护任务巡检：待处理 {} 条，提醒 {} 条，升级 {} 条",
                        result.get("scanned"), result.get("reminded"), result.get("escalated"));
            }
        } catch (Exception e) {
            log.error("照护任务巡检执行失败", e);
        }
    }
}
