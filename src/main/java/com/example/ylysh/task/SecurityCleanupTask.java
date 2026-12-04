package com.example.ylysh.task;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.AuditLog;
import com.example.ylysh.entity.IotReportNonce;
import com.example.ylysh.mapper.IotReportNonceMapper;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.LocationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 安全数据定时清理：IoT nonce 只需覆盖签名时间窗，审计日志按合规要求留存 90 天。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SecurityCleanupTask {

    /** nonce 保留时长：覆盖 ±5 分钟时间窗即可，放宽到 24 小时便于排查重放 */
    private static final int NONCE_RETAIN_HOURS = 24;
    /** 审计日志保留天数 */
    private static final int AUDIT_RETAIN_DAYS = 90;

    private final IotReportNonceMapper iotReportNonceMapper;
    private final AuditLogService auditLogService;
    private final LocationService locationService;

    @Scheduled(cron = "0 30 3 * * ?")
    @SchedulerLock(name = "securityCleanup", lockAtMostFor = "PT1H")
    public void cleanup() {
        LocalDateTime nonceBefore = LocalDateTime.now().minusHours(NONCE_RETAIN_HOURS);
        int nonces = iotReportNonceMapper.delete(Wrappers.<IotReportNonce>lambdaQuery()
                .lt(IotReportNonce::getCreateTime, nonceBefore));

        LocalDateTime auditBefore = LocalDateTime.now().minusDays(AUDIT_RETAIN_DAYS);
        auditLogService.remove(Wrappers.<AuditLog>lambdaQuery()
                .lt(AuditLog::getCreateTime, auditBefore));

        // 定位点按各老人隐私设置中的保留天数清理，默认 30 天
        int locations = locationService.purgeExpired();

        log.info("安全数据清理完成：删除 {} 小时前的 nonce {} 条，删除 {} 天前的审计日志，删除过期定位点 {} 条",
                NONCE_RETAIN_HOURS, nonces, AUDIT_RETAIN_DAYS, locations);
    }
}
