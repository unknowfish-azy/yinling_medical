package com.example.ylysh.eda;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 看门狗：回收过期租约、把超时任务按规则终止或重试。
 * <p>
 * 与 Worker 分开部署的原因是它必须"永远在线"——Worker 全挂时，
 * 也要有人把卡在 RUNNING 的任务放回队列。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "eda.watchdog.enabled", havingValue = "true", matchIfMissing = true)
public class EdaWatchdog {

    private final EdaTaskService taskService;

    @Scheduled(fixedDelayString = "${eda.watchdog.interval-ms:15000}")
    public void sweep() {
        try {
            int recovered = taskService.recoverExpiredLeases();
            int timedOut = taskService.sweepTimeouts();
            if (recovered > 0 || timedOut > 0) {
                log.warn("看门狗回收租约 {} 个，处理超时 {} 个", recovered, timedOut);
            }
        } catch (Exception e) {
            log.warn("看门狗本轮执行失败：{}", e.getMessage());
        }
    }
}
