package com.example.ylysh.task;

import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 通知补偿任务：失败重试与免打扰时段结束后的早间聚合发送。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotifyRetryTask {

    private final NotificationService notificationService;

    @Scheduled(fixedDelay = 300000)
    @SchedulerLock(name = "notifyRetry", lockAtMostFor = "PT5M")
    public void run() {
        try {
            int retried = notificationService.retryFailed();
            int flushed = notificationService.flushQuietHours();
            if (retried > 0 || flushed > 0) {
                log.info("通知补偿任务：重试成功 {} 条，免打扰聚合发送 {} 条", retried, flushed);
            }
        } catch (Exception e) {
            log.warn("通知补偿任务执行失败：{}", e.getMessage());
        }
    }
}
