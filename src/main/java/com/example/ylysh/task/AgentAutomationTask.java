package com.example.ylysh.task;

import com.example.ylysh.service.AgentAutomationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 智能体自动化规则执行器：每 10 分钟检查一次到点规则。
 * <p>
 * 同一轮任务只在一个实例执行由 ShedLock 保证；规则本身按「当天只跑一次」去重，
 * 即使任务被重复触发也不会重复建待办或重复发提醒。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentAutomationTask {

    private final AgentAutomationService automationService;

    @Scheduled(cron = "0 */10 * * * ?")
    @SchedulerLock(name = "agentAutomationRun", lockAtMostFor = "PT9M")
    public void run() {
        int executed = automationService.runDue(LocalDateTime.now());
        if (executed > 0) {
            log.info("智能体自动化本轮执行 {} 条规则", executed);
        }
    }
}
