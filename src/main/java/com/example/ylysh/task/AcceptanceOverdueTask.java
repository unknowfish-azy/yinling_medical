package com.example.ylysh.task;

import com.example.ylysh.service.AcceptanceNotifyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 验收逾期扫描：每小时检查一次，触发逾期通知。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "ylysh.acceptance", name = "overdue-scan-enabled", havingValue = "true",
        matchIfMissing = false)
public class AcceptanceOverdueTask {

    private final AcceptanceNotifyService service;

    @Scheduled(cron = "0 5 * * * *")
    public void scan() {
        try {
            service.scanOverdue();
        } catch (Exception exception) {
            log.error("验收逾期扫描失败：{}", exception.getMessage(), exception);
        }
    }
}
