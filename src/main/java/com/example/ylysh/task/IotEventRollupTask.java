package com.example.ylysh.task;

import com.example.ylysh.service.IotEventHourlyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * IoT 事件小时聚合任务：每小时第 5 分钟重算最近 3 个完整小时。
 * <p>
 * 多算两小时是为了覆盖设备补传、断网恢复后的延迟入库。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IotEventRollupTask {

    private final IotEventHourlyService hourlyService;

    @Scheduled(cron = "0 5 * * * ?")
    @SchedulerLock(name = "iotEventRollup", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void rollup() {
        LocalDateTime now = LocalDateTime.now();
        int affected = 0;
        for (int i = 1; i <= 3; i++) {
            try {
                affected += hourlyService.rollup(now.minusHours(i));
            } catch (Exception e) {
                log.warn("IoT 小时聚合失败 hour={}：{}", now.minusHours(i), e.getMessage());
            }
        }
        if (affected > 0) {
            log.info("IoT 小时聚合完成，写入/更新 {} 行", affected);
        }
    }
}
