package com.example.ylysh.task;

import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.MedicationPlanService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 应服剂次台账的每日物化任务。
 * <p>
 * 为什么要在提醒之前先把未来几天展开：依从率的分母必须是「当时本应服几次」。
 * 如果每次统计都用当前计划回推，老人今天改了服药时间，过去 14 天的分母就变了，
 * 昨天还是 85% 的依从率明天会变成 78%——这种数字没法给社区医生看。
 * 展开成台账后，历史是历史，计划变更只影响未来。
 * <p>
 * 00:10 执行：避开 00:00 的备份与月初的报表任务；重复执行由唯一键保证幂等。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DoseTaskMaterializeTask {

    private final MedicationPlanService medicationPlanService;
    private final DoseTaskService doseTaskService;

    /**
     * 启动时补一次：便携版/演示环境常常是今天才启动，等到 00:10 才有台账，
     * 计划页会先看到一整片「未物化」。这里只展开未来 4 天，成本可忽略。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void materializeOnStartup() {
        int created = materialize(4);
        if (created > 0) {
            log.info("启动时补建应服剂次 {} 条", created);
        }
    }

    @Scheduled(cron = "0 10 0 * * ?")
    @SchedulerLock(name = "doseTaskMaterialize", lockAtMostFor = "PT30M")
    public void materializeDaily() {
        materialize(DoseTaskService.DEFAULT_MATERIALIZE_DAYS);
    }

    private int materialize(int days) {
        List<MedicationPlan> plans = medicationPlanService.list();
        if (plans.isEmpty()) {
            return 0;
        }
        Map<Long, List<MedicationPlan>> byElder = plans.stream()
                .filter(plan -> plan.getElderId() != null)
                .collect(Collectors.groupingBy(MedicationPlan::getElderId));

        int created = 0;
        int failed = 0;
        for (Map.Entry<Long, List<MedicationPlan>> entry : byElder.entrySet()) {
            try {
                created += doseTaskService.materializeForElder(entry.getKey(), entry.getValue(), days);
            } catch (Exception e) {
                failed++;
                log.warn("应服剂次物化失败，elderId={}，原因：{}", entry.getKey(), e.getMessage());
            }
        }
        log.info("应服剂次台账物化完成：老人 {} 位，区间 {} 天，新增 {} 条，失败 {} 位",
                byElder.size(), days, created, failed);
        return created;
    }
}
