package com.example.ylysh.task;

import com.example.ylysh.service.ProactiveCareService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 主动巡检定时任务：每天 08:00 扫描全部老人，风险达阈值自动生成待确认预警。
 * 家属确认后才转社区工单，避免机器直接给社区派单造成骚扰。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProactiveCareTask {

    private final ProactiveCareService proactiveCareService;

    @Scheduled(cron = "0 0 8 * * ?")
    @SchedulerLock(name = "proactiveCareScan", lockAtMostFor = "PT1H")
    public void scan() {
        run(com.example.ylysh.entity.AgentProactiveDialog.TRIGGER_MORNING_REVIEW);
    }

    /**
     * 日间增量巡检：10/14/18 点再扫一次，让当天新出现的风险也能生成处置卡。
     * 同一天已有预警的老人会被跳过，不会与晨间巡检重复。
     */
    @Scheduled(cron = "0 10 10,14,18 * * ?")
    @SchedulerLock(name = "proactiveCareIncremental", lockAtMostFor = "PT30M")
    public void scanIncremental() {
        run(com.example.ylysh.entity.AgentProactiveDialog.TRIGGER_EVENT_ALERT);
    }

    private void run(String triggerType) {
        try {
            Map<String, Object> result = proactiveCareService.scanAll(triggerType);
            log.info("主动巡检完成（{}），扫描 {} 人，新增预警 {} 条，已存在跳过 {} 条",
                    triggerType, result.get("scanned"), result.get("created"), result.get("skipped"));
        } catch (Exception e) {
            log.error("主动巡检任务执行失败", e);
        }
    }
}
