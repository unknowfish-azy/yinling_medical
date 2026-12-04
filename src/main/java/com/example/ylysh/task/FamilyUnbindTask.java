package com.example.ylysh.task;

import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 解绑冷静期清理：24 小时到期后真正解除绑定关系。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FamilyUnbindTask {

    private final FamilyElderService familyElderService;

    @Scheduled(fixedDelay = 600000)
    @SchedulerLock(name = "familyUnbindPurge", lockAtMostFor = "PT10M")
    public void purge() {
        try {
            int removed = familyElderService.purgeExpiredUnbind();
            if (removed > 0) {
                log.info("解绑冷静期到期，已清理 {} 条绑定关系", removed);
            }
        } catch (Exception e) {
            log.warn("解绑冷静期清理失败：{}", e.getMessage());
        }
    }
}
