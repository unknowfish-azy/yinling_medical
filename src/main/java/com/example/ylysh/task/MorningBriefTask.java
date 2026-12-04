package com.example.ylysh.task;

import com.example.ylysh.service.MorningBriefService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 每日晨间简报：07:30 把昨天的服药小结、今天要关注的事推给家属。
 * <p>
 * 与 08:00 的主动巡检分开：简报是「告知」，巡检是「预警 + 处置卡」，
 * 两者都按天幂等，不会因为重叠执行而重复推送。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MorningBriefTask {

    private final MorningBriefService morningBriefService;

    @Scheduled(cron = "0 30 7 * * ?")
    @SchedulerLock(name = "agentMorningBrief", lockAtMostFor = "PT30M")
    public void send() {
        try {
            Map<String, Object> result = morningBriefService.sendMorningBriefs();
            log.info("晨间简报推送完成：扫描 {} 人，发送 {} 人，跳过 {} 人",
                    result.get("scanned"), result.get("sent"), result.get("skipped"));
        } catch (Exception e) {
            log.error("晨间简报任务执行失败", e);
        }
    }
}
