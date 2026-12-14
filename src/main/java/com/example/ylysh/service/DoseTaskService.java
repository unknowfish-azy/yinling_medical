package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.DoseTask;
import com.example.ylysh.entity.MedicationEvent;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.mapper.DoseTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 应服剂次台账服务：负责「物化」和「结算」两件事。
 * <ul>
 *   <li><b>物化</b>：把启用中的用药计划展开成未来 N 天的 dose_task，
 *       唯一键 (plan_id, due_date, due_time) 保证重复执行幂等；</li>
 *   <li><b>结算</b>：语音/照片记录确认或超时后，把对应剂次置为已服/漏服，
 *       让台账与记录两条线始终对得上。</li>
 * </ul>
 * 取数统一走 {@link DoseLedger}（台账优先、缺失回退计划推算），
 * 上层服务不要再直接调 {@link DoseSchedule}，否则又会出现两套分母。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DoseTaskService {

    /** 默认物化天数：今天 + 未来 7 天 */
    public static final int DEFAULT_MATERIALIZE_DAYS = 8;

    private final DoseTaskMapper doseTaskMapper;
    /** 事实事件是台账的旁路轨迹：写入失败不能影响结算主流程 */
    private final MedicationEventService medicationEventService;

    /**
     * 按计划物化应服剂次，返回新增条数。
     * <p>
     * 今天的「未来时间点」不物化：早上 8 点就把晚上的药算成应服，会让依从率凭空下降；
     * 等到提醒真正触发时再由 {@link #linkRecord} 补建，口径与 {@link DoseSchedule} 保持一致。
     */
    public int materialize(Long elderId, List<MedicationPlan> plans, LocalDate from, LocalDate to) {
        if (elderId == null || plans == null || plans.isEmpty() || from == null || to == null) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        List<MedicationPlan> enabled = plans.stream()
                .filter(plan -> plan != null && Integer.valueOf(MedicationPlan.STATUS_ENABLED).equals(plan.getStatus()))
                .filter(plan -> plan.getRemindTime() != null)
                .toList();
        if (enabled.isEmpty()) {
            return 0;
        }

        Set<String> existing = new HashSet<>();
        List<DoseTask> existingTasks = listBetween(elderId, from, to);
        for (DoseTask task : existingTasks) {
            existing.add(slotKey(task.getPlanId(), task.getDueDate(), task.getDueTime()));
        }
        cancelDisabled(plans, existingTasks, from);

        int inserted = 0;
        for (LocalDate day = from; day.isBefore(to); day = day.plusDays(1)) {
            for (MedicationPlan plan : enabled) {
                if (plan.getCreatedAt() != null
                        && !plan.getCreatedAt().isBefore(day.plusDays(1).atStartOfDay())) {
                    continue;
                }
                LocalTime time = plan.getRemindTime();
                if (day.equals(LocalDate.now()) && time.isAfter(now.toLocalTime())) {
                    continue;
                }
                if (!existing.add(slotKey(plan.getId(), day, time))) {
                    continue;
                }
                try {
                    doseTaskMapper.insert(newTask(plan, day, time, now));
                    inserted++;
                } catch (DuplicateKeyException e) {
                    // 并发物化或上一次任务已写入：唯一键兜住，忽略即可
                }
            }
        }
        if (inserted > 0) {
            log.info("应服剂次台账物化完成，elderId={}，区间 [{} - {})，新增 {} 条", elderId, from, to, inserted);
        }
        return inserted;
    }

    /** 按老人当前启用计划物化未来几天 */
    public int materializeForElder(Long elderId, List<MedicationPlan> plans, int days) {
        LocalDate today = LocalDate.now();
        return materialize(elderId, plans, today, today.plusDays(Math.max(days, 1)));
    }

    /**
     * 计划停用后，把该计划未来尚未结算的剂次置为「已取消」。
     * 停用当天之前已经发生（已服/漏服）的剂次不动，否则历史依从率会被追溯改写。
     */
    private void cancelDisabled(List<MedicationPlan> plans, List<DoseTask> tasks, LocalDate today) {
        Set<Long> known = new HashSet<>();
        Set<Long> enabled = new HashSet<>();
        for (MedicationPlan plan : plans) {
            if (plan == null || plan.getId() == null) {
                continue;
            }
            known.add(plan.getId());
            if (Integer.valueOf(MedicationPlan.STATUS_ENABLED).equals(plan.getStatus())) {
                enabled.add(plan.getId());
            }
        }
        for (DoseTask task : tasks) {
            if (task.getPlanId() == null || !known.contains(task.getPlanId())
                    || enabled.contains(task.getPlanId())
                    || !Integer.valueOf(DoseTask.STATUS_PENDING).equals(task.getStatus())
                    || task.getDueDate() == null || task.getDueDate().isBefore(today)) {
                continue;
            }
            DoseTask.assertCanTransit(task.getStatus(), DoseTask.STATUS_CANCELLED);
            DoseTask update = new DoseTask();
            update.setId(task.getId());
            update.setStatus(DoseTask.STATUS_CANCELLED);
            update.setUpdatedAt(LocalDateTime.now());
            doseTaskMapper.updateById(update);
            task.setStatus(DoseTask.STATUS_CANCELLED);
            recordEvent(task, MedicationEvent.TYPE_DOSE_CANCELLED,
                    MedicationEvent.SOURCE_SYSTEM_PLAN, null, "system", 1.0,
                    MedicationEvent.VERIFICATION_VERIFIED, "计划停用，取消未来剂次");
            log.info("计划已停用，取消未来剂次 taskId={}，planId={}，日期={}",
                    task.getId(), task.getPlanId(), task.getDueDate());
        }
    }

    /**
     * 提醒触发时补建当天剂次并回填记录ID。
     * 计划当天新加、或服务停机错过了凌晨物化，都靠这里补齐。
     */
    public DoseTask linkRecord(MedicationPlan plan, VoiceRecord record) {
        if (plan == null || record == null || plan.getId() == null) {
            return null;
        }
        LocalDate day = record.getCreatedAt() == null
                ? LocalDate.now() : record.getCreatedAt().toLocalDate();
        LocalTime time = plan.getRemindTime() == null
                ? (record.getCreatedAt() == null ? LocalTime.NOON : record.getCreatedAt().toLocalTime())
                : plan.getRemindTime();

        DoseTask task = doseTaskMapper.selectOne(Wrappers.<DoseTask>lambdaQuery()
                .eq(DoseTask::getPlanId, plan.getId())
                .eq(DoseTask::getDueDate, day)
                .eq(DoseTask::getDueTime, time)
                .last("LIMIT 1"));
        if (task == null) {
            task = newTask(plan, day, time, LocalDateTime.now());
            task.setStatus(DoseTask.STATUS_PENDING);
            try {
                doseTaskMapper.insert(task);
            } catch (DuplicateKeyException e) {
                task = doseTaskMapper.selectOne(Wrappers.<DoseTask>lambdaQuery()
                        .eq(DoseTask::getPlanId, plan.getId())
                        .eq(DoseTask::getDueDate, day)
                        .eq(DoseTask::getDueTime, time)
                        .last("LIMIT 1"));
            }
        }
        if (task == null) {
            return null;
        }
        boolean newlyLinked = task.getRecordId() == null;
        if (record.getId() != null) {
            DoseTask update = new DoseTask();
            update.setId(task.getId());
            update.setRecordId(record.getId());
            update.setUpdatedAt(LocalDateTime.now());
            doseTaskMapper.updateById(update);
            task.setRecordId(record.getId());
        }
        if (newlyLinked) {
            recordEvent(task, MedicationEvent.TYPE_REMINDER_SENT,
                    MedicationEvent.SOURCE_SYSTEM_PLAN,
                    record.getId() == null ? null : String.valueOf(record.getId()),
                    "system", 1.0, MedicationEvent.VERIFICATION_VERIFIED,
                    "提醒触发并关联记录");
        }
        return task;
    }

    /**
     * 记录结算：把语音/照片记录的状态映射到台账。
     * <ul>
     *   <li>已确认(3) → 已服(1)</li>
     *   <li>疑似(6)/严重漏服(7) → 漏服(2)</li>
     *   <li>需关注(5)/待确认(0) → 保持待服，等后续处置</li>
     *   <li>记录带 skipReason 且为主动跳过 → 已跳过(3)</li>
     * </ul>
     */
    public void settle(VoiceRecord record) {
        if (record == null || record.getId() == null) {
            return;
        }
        int target = targetStatus(record);
        if (target < 0) {
            return;
        }
        DoseTask task = doseTaskMapper.selectOne(Wrappers.<DoseTask>lambdaQuery()
                .eq(DoseTask::getRecordId, record.getId())
                .last("LIMIT 1"));
        if (task == null) {
            return;
        }
        if (Integer.valueOf(target).equals(task.getStatus())) {
            return;
        }
        DoseTask.assertCanTransit(task.getStatus(), target);
        DoseTask update = new DoseTask();
        update.setId(task.getId());
        update.setStatus(target);
        update.setUpdatedAt(LocalDateTime.now());
        doseTaskMapper.updateById(update);
        recordSettlementEvent(task, record, target);
    }

    /** 记录状态 → 台账状态；返回 -1 表示不改变台账 */
    private int targetStatus(VoiceRecord record) {
        Integer status = record.getStatus();
        if (status == null) {
            return -1;
        }
        // 老人明确表示「这顿不吃/医嘱停了」：即使记录状态还是待确认，也应记为已跳过而不是漏服
        if (record.getSkipReason() != null && !record.getSkipReason().isBlank()) {
            return DoseTask.STATUS_SKIPPED;
        }
        return switch (status) {
            case VoiceRecord.STATUS_CONFIRMED -> DoseTask.STATUS_TAKEN;
            case VoiceRecord.STATUS_SUSPECTED, VoiceRecord.STATUS_SEVERE -> DoseTask.STATUS_MISSED;
            default -> -1;
        };
    }

    /** 计划停用或删除后，取消未来未结算的剂次。
     * 已经是已服/漏服的历史剂次保留，否则历史依从率会被改写。
     */
    public int cancelFuture(Long planId, LocalDate from) {
        if (planId == null) {
            return 0;
        }
        LocalDate start = from == null ? LocalDate.now() : from;
        List<DoseTask> pending = doseTaskMapper.selectList(Wrappers.<DoseTask>lambdaQuery()
                .eq(DoseTask::getPlanId, planId)
                .ge(DoseTask::getDueDate, start)
                .eq(DoseTask::getStatus, DoseTask.STATUS_PENDING));
        DoseTask update = new DoseTask();
        update.setStatus(DoseTask.STATUS_CANCELLED);
        update.setUpdatedAt(LocalDateTime.now());
        int rows = doseTaskMapper.update(update, Wrappers.<DoseTask>lambdaUpdate()
                .eq(DoseTask::getPlanId, planId)
                .ge(DoseTask::getDueDate, start)
                .eq(DoseTask::getStatus, DoseTask.STATUS_PENDING));
        if (rows > 0) {
            for (DoseTask task : pending) {
                task.setStatus(DoseTask.STATUS_CANCELLED);
                recordEvent(task, MedicationEvent.TYPE_DOSE_CANCELLED,
                        MedicationEvent.SOURCE_SYSTEM_PLAN, null, "system", 1.0,
                        MedicationEvent.VERIFICATION_VERIFIED, "计划停用/删除，取消未来剂次");
            }
            log.info("计划停用，取消未来应服剂次 {} 条，planId={}，起始 {}", rows, planId, start);
        }
        return rows;
    }

    /**
     * 取消单个尚未结算的剂次：家属（或经家属确认的智能体）说「明天早上那顿不吃了」时用。
     * <p>
     * 与 {@link #cancelFuture} 的区别：这里只动这一剂，不碰用药计划与其他日期的剂次。
     * 只允许从「待服」转「已取消」；已服/漏服/已跳过属于历史结论，不再回退改写依从率。
     *
     * @param taskId 剂次 id
     * @param reason 取消原因，写入用药事实事件
     * @return true 表示本次确实取消成功
     */
    public boolean cancelDose(Long taskId, String reason) {
        if (taskId == null) {
            return false;
        }
        DoseTask task = doseTaskMapper.selectById(taskId);
        if (task == null || !Integer.valueOf(DoseTask.STATUS_PENDING).equals(task.getStatus())) {
            return false;
        }
        DoseTask.assertCanTransit(task.getStatus(), DoseTask.STATUS_CANCELLED);
        DoseTask update = new DoseTask();
        update.setStatus(DoseTask.STATUS_CANCELLED);
        update.setUpdatedAt(LocalDateTime.now());
        // 条件更新：与「家属补记」并发时，不能把已经补记成已服的剂次再取消掉
        int rows = doseTaskMapper.update(update, Wrappers.<DoseTask>lambdaUpdate()
                .eq(DoseTask::getId, taskId)
                .eq(DoseTask::getStatus, DoseTask.STATUS_PENDING));
        if (rows == 0) {
            return false;
        }
        task.setStatus(DoseTask.STATUS_CANCELLED);
        String detail = reason == null || reason.isBlank() ? "家属取消单次用药" : reason;
        recordEvent(task, MedicationEvent.TYPE_DOSE_CANCELLED,
                MedicationEvent.SOURCE_FAMILY_CONFIRM, null, operatorRole(), 1.0,
                MedicationEvent.VERIFICATION_VERIFIED, detail);
        log.info("取消单次应服剂次 {}，药名 {}，日期 {}", taskId, task.getMedicineName(), task.getDueDate());
        return true;
    }

    /**
     * 人工补记某一剂次（家属代确认「已经吃过了」或标记「这顿跳过」）。
     * 只允许在待服/漏服状态上改动，已服与已取消的不再被覆盖。
     */
    /**
     * 剂次归属的老人 id；不存在返回 null。
     * <p>
     * 人工补记是唯一按 {@code dose_task.id} 直接寻址的写接口，调用方必须先拿它做归属校验，
     * 否则 id 可遍历，谁都能改别人老人的剂次。
     */
    public Long elderIdOf(Long taskId) {
        if (taskId == null) {
            return null;
        }
        DoseTask task = doseTaskMapper.selectById(taskId);
        return task == null ? null : task.getElderId();
    }

    /** 语音记录关联的剂次；未关联返回 null */
    public DoseTask taskOfRecord(Long recordId) {
        if (recordId == null) {
            return null;
        }
        return doseTaskMapper.selectOne(Wrappers.<DoseTask>lambdaQuery()
                .eq(DoseTask::getRecordId, recordId)
                .last("LIMIT 1"));
    }

    /** 语音记录关联的剂次ID；未关联返回 null */
    public Long taskIdOfRecord(Long recordId) {
        DoseTask task = taskOfRecord(recordId);
        return task == null ? null : task.getId();
    }

    /**
     * 撤销一次“已服”结算：只在剂次仍由该记录结算时允许。
     * <p>
     * 这不是通用状态回退：方法内部用 {@code status=已服 AND record_id=?} 条件更新，
     * 调用方必须先完成时间窗与核验状态校验。纠正事件由调用方在同一事务内追加。
     *
     * @return true 表示剂次已从已服回到待服；false 表示无需撤销或已被其他操作改变
     */
    public boolean reopenConfirmed(Long recordId) {
        if (recordId == null) {
            return false;
        }
        DoseTask task = taskOfRecord(recordId);
        if (task == null) {
            return false;
        }
        DoseTask update = new DoseTask();
        update.setStatus(DoseTask.STATUS_PENDING);
        update.setUpdatedAt(LocalDateTime.now());
        return doseTaskMapper.update(update, Wrappers.<DoseTask>lambdaUpdate()
                .eq(DoseTask::getId, task.getId())
                .eq(DoseTask::getRecordId, recordId)
                .eq(DoseTask::getStatus, DoseTask.STATUS_TAKEN)) > 0;
    }

    public boolean markManual(Long taskId, int status) {
        if (taskId == null || (status != DoseTask.STATUS_TAKEN && status != DoseTask.STATUS_SKIPPED)) {
            return false;
        }
        DoseTask update = new DoseTask();
        update.setStatus(status);
        update.setSource("manual");
        update.setUpdatedAt(LocalDateTime.now());
        // 条件更新：先查再改会在「家属补记」与「管理员停用计划取消未来剂次」并发时，
        // 把 CANCELLED 覆盖回 TAKEN，等于把已取消的剂次又算成已服
        int rows = doseTaskMapper.update(update, Wrappers.<DoseTask>lambdaUpdate()
                .eq(DoseTask::getId, taskId)
                .in(DoseTask::getStatus, DoseTask.STATUS_PENDING, DoseTask.STATUS_MISSED));
        if (rows == 0) {
            return false;
        }
        DoseTask task = doseTaskMapper.selectById(taskId);
        if (task != null) {
            boolean taken = status == DoseTask.STATUS_TAKEN;
            Long operatorId = UserContext.getUserId();
            MedicationEvent event = baseEvent(task,
                    taken ? MedicationEvent.TYPE_FAMILY_CONFIRMED : MedicationEvent.TYPE_DOSE_SKIPPED,
                    MedicationEvent.SOURCE_FAMILY_CONFIRM, null,
                    1.0,
                    MedicationEvent.VERIFICATION_VERIFIED,
                    "人工补记 status=" + status);
            event.setOperatorId(operatorId);
            event.setOperatorRole(operatorRole());
            event.setVerifiedBy(operatorId);
            event.setVerifiedAt(LocalDateTime.now());
            safeRecord(event);
        }
        return true;
    }

    // ---------------- 取数：全部委托 DoseLedger ----------------

    public DoseLedger.Due dueBetween(Long elderId, List<MedicationPlan> plans,
                                     LocalDate start, LocalDate endExclusive) {
        return DoseLedger.dueBetween(plans, tasksBetween(elderId, start, endExclusive), start, endExclusive);
    }

    /**
     * 把一个窗口内的「应服剂次」和「服药记录」缝成一次口径快照。
     * <p>
     * 报告、统计、首页、智能体都要回答「这段时间依从率多少」。如果各自写
     * {@code 已确认 ÷ 记录条数}，同一个老人同一天会出现三个数：
     * 待确认的剂次被当成没吃、系统识别失败被算作老人漏服、
     * 一条记录都没有时还会算出 100%——这些都不是"口径微调"，
     * 而是把系统自己的问题记在老人账上。
     * <p>
     * 口径本身只在 {@link MedicationMetrics} 实现一次，这里只做"取应服 + 交给它算"，
     * 上层不要再自己拼分母。
     *
     * @param plans   该老人的用药计划（启用中的）
     * @param start   窗口起（含）
     * @param endExclusive 窗口止（不含），通常传"今天 + 1 天"
     * @param records 同一窗口内的服药记录，调用方按 createdAt 过滤好
     */
    public MedicationMetrics.Snapshot snapshotOf(Long elderId, List<MedicationPlan> plans,
                                                 LocalDate start, LocalDate endExclusive,
                                                 Collection<VoiceRecord> records) {
        if (elderId == null || start == null || endExclusive == null) {
            return MedicationMetrics.of(records, 0);
        }
        int due = dueBetween(elderId, plans, start, endExclusive).count();
        return MedicationMetrics.of(records, due);
    }

    /**
     * 多老人合并口径：逐个老人算应服再累加，避免把不同老人的计划混进一次推算。
     */
    public MedicationMetrics.Snapshot snapshotOf(List<Long> elderIds,
                                                 Function<Long, List<MedicationPlan>> plansOf,
                                                 LocalDate start, LocalDate endExclusive,
                                                 Collection<VoiceRecord> records) {
        if (elderIds == null || elderIds.isEmpty()) {
            return MedicationMetrics.of(records, 0);
        }
        int due = 0;
        for (Long elderId : elderIds) {
            due += dueBetween(elderId, plansOf.apply(elderId), start, endExclusive).count();
        }
        return MedicationMetrics.of(records, due);
    }

    /**
     * 多老人的应服口径一次取齐：一条 IN 查询捞台账，再逐人交 {@link DoseLedger} 推算。
     * <p>
     * 上层看板如果逐个老人调 {@link #snapshotOf}，每位老人要跑两条 SQL；
     * 一百位老人就是两百次数据库往返，数据量上来后整个页面会被拖住。
     * 口径本身仍在 {@link MedicationMetrics}，这里只省掉重复取数。
     *
     * @param plansOf   老人 ID → 启用中的用药计划（缺失按无计划处理）
     * @param recordsOf 老人 ID → 同一窗口内的服药记录（调用方按 createdAt 过滤好）
     */
    public Map<Long, MedicationMetrics.Snapshot> snapshotPerElder(List<Long> elderIds,
                                                                  Function<Long, List<MedicationPlan>> plansOf,
                                                                  LocalDate start, LocalDate endExclusive,
                                                                  Function<Long, Collection<VoiceRecord>> recordsOf) {
        Map<Long, MedicationMetrics.Snapshot> result = new LinkedHashMap<>();
        if (elderIds == null || elderIds.isEmpty() || start == null || endExclusive == null) {
            return result;
        }
        Map<Long, List<DoseTask>> tasksByElder = tasksPerElder(elderIds, start, endExclusive);
        for (Long elderId : elderIds) {
            List<MedicationPlan> plans = plansOf == null ? List.of() : plansOf.apply(elderId);
            if (plans == null) {
                plans = List.of();
            }
            int due = DoseLedger.dueBetween(plans,
                    tasksByElder.getOrDefault(elderId, List.of()), start, endExclusive).count();
            Collection<VoiceRecord> records = recordsOf == null ? List.of() : recordsOf.apply(elderId);
            result.put(elderId, MedicationMetrics.of(records, due));
        }
        return result;
    }

    /**
     * 多老人的台账一次取齐，按老人分组。
     * <p>
     * 给「同一位老人要在多个不同窗口上反复推算」的场景用：效果评估按每条预警的锚点日
     * 各取前后 N 天，锚点因人而异，没法用一次 {@link #snapshotPerElder} 算完。
     * 若在循环里逐个调 {@link #dueBetween}，每位老人每个窗口一次 SQL，
     * 几十条样本就是上百次往返。这里先按并集范围捞一次，再在内存里按窗口切。
     *
     * @param start        台账日期起（含）
     * @param endExclusive 台账日期止（不含）
     */
    public Map<Long, List<DoseTask>> tasksPerElder(Collection<Long> elderIds,
                                                   LocalDate start, LocalDate endExclusive) {
        if (elderIds == null || elderIds.isEmpty() || start == null || endExclusive == null) {
            return Map.of();
        }
        return doseTaskMapper.selectList(
                        Wrappers.<DoseTask>lambdaQuery()
                                .in(DoseTask::getElderId, elderIds)
                                .ge(DoseTask::getDueDate, start)
                                .lt(DoseTask::getDueDate, endExclusive))
                .stream().collect(Collectors.groupingBy(DoseTask::getElderId));
    }

    public DoseLedger.Due dueLastDays(Long elderId, List<MedicationPlan> plans, int days) {
        int window = Math.max(days, 1);
        LocalDate today = LocalDate.now();
        LocalDate start = today.minusDays(window - 1L);
        LocalDate end = today.plusDays(1);
        return DoseLedger.dueBetween(plans, tasksBetween(elderId, start, end), start, end);
    }

    public DoseLedger.Due dueOn(Long elderId, List<MedicationPlan> plans, LocalDate day) {
        if (day == null) {
            return new DoseLedger.Due(0, 0, 0);
        }
        LocalDate end = day.plusDays(1);
        return DoseLedger.dueBetween(plans, tasksBetween(elderId, day, end), day, end);
    }

    /** 逐日应服剂次，供统计页一次取完，避免按天查库 */
    public Map<LocalDate, DoseLedger.Due> duePerDay(Long elderId, List<MedicationPlan> plans,
                                                    LocalDate start, LocalDate endExclusive) {
        Map<LocalDate, DoseLedger.Due> result = new LinkedHashMap<>();
        if (start == null || endExclusive == null || !start.isBefore(endExclusive)) {
            return result;
        }
        List<DoseTask> tasks = tasksBetween(elderId, start, endExclusive);
        for (LocalDate day = start; day.isBefore(endExclusive); day = day.plusDays(1)) {
            result.put(day, DoseLedger.dueBetween(plans, tasks, day, day.plusDays(1)));
        }
        return result;
    }

    /** 台账明细（日历视图用），按日期与时间排序 */
    public List<DoseTask> listBetween(Long elderId, LocalDate start, LocalDate endExclusive) {
        return tasksBetween(elderId, start, endExclusive).stream()
                .sorted(Comparator.comparing(DoseTask::getDueDate).thenComparing(DoseTask::getDueTime))
                .toList();
    }

    private List<DoseTask> tasksBetween(Long elderId, LocalDate start, LocalDate endExclusive) {
        if (elderId == null || start == null || endExclusive == null) {
            return List.of();
        }
        return doseTaskMapper.selectList(Wrappers.<DoseTask>lambdaQuery()
                .eq(DoseTask::getElderId, elderId)
                .ge(DoseTask::getDueDate, start)
                .lt(DoseTask::getDueDate, endExclusive));
    }

    /**
     * 日历看板：每天的应服/已服/漏服/待服，并标注这一天的应服数来自台账还是计划推算。
     */
    public Map<String, Object> board(Long elderId, List<MedicationPlan> plans, int days) {
        int window = Math.min(30, Math.max(1, days));
        LocalDate today = LocalDate.now();
        LocalDate start = today.minusDays(window - 1L);
        LocalDate end = today.plusDays(1);

        List<DoseTask> tasks = tasksBetween(elderId, start, end);
        Map<LocalDate, List<DoseTask>> byDay = new LinkedHashMap<>();
        for (DoseTask task : tasks) {
            byDay.computeIfAbsent(task.getDueDate(), key -> new ArrayList<>()).add(task);
        }

        List<Map<String, Object>> items = new ArrayList<>();
        int totalDue = 0;
        int totalTaken = 0;
        int totalMissed = 0;
        int totalSkipped = 0;
        int totalUnconfirmed = 0;
        int ledgerDays = 0;
        for (LocalDate day = start; day.isBefore(end); day = day.plusDays(1)) {
            List<DoseTask> dayTasks = byDay.getOrDefault(day, List.of());
            DoseLedger.Due due = DoseLedger.dueBetween(plans, dayTasks, day, day.plusDays(1));
            if (due.hasLedger()) {
                ledgerDays++;
            }
            int taken = (int) dayTasks.stream()
                    .filter(task -> Integer.valueOf(DoseTask.STATUS_TAKEN).equals(task.getStatus())).count();
            int missed = (int) dayTasks.stream()
                    .filter(task -> Integer.valueOf(DoseTask.STATUS_MISSED).equals(task.getStatus())).count();
            int skipped = (int) dayTasks.stream()
                    .filter(task -> Integer.valueOf(DoseTask.STATUS_SKIPPED).equals(task.getStatus())).count();
            // 未确认 = 应服 - 已服 - 漏服 - 跳过。
            // 为什么要单列：历史日期没有台账时（回退计划推算）已服/漏服都是 0，
            // 只报「应服 40、已服 1、漏服 0」会让剩下的 39 剂凭空消失，
            // 家属会误读成「漏服 0 说明都按时吃了」——恰恰相反，是没有记录。
            int unconfirmed = Math.max(0, due.count() - taken - missed - skipped);
            totalDue += due.count();
            totalTaken += taken;
            totalMissed += missed;
            totalSkipped += skipped;
            totalUnconfirmed += unconfirmed;

            Map<String, Object> one = new LinkedHashMap<>();
            one.put("date", day.toString());
            one.put("due", due.count());
            one.put("taken", taken);
            one.put("missed", missed);
            one.put("skipped", skipped);
            one.put("unconfirmed", unconfirmed);
            one.put("source", due.source());
            one.put("tasks", dayTasks.stream().map(this::brief).toList());
            items.add(one);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", window);
        data.put("from", start.toString());
        data.put("to", today.toString());
        data.put("due", totalDue);
        data.put("taken", totalTaken);
        data.put("missed", totalMissed);
        data.put("skipped", totalSkipped);
        data.put("unconfirmed", totalUnconfirmed);
        data.put("ledgerDays", ledgerDays);
        data.put("items", items);
        data.put("rule", "应服剂次以台账为准；台账缺失的日期回退到当前计划推算（source=plan_estimate）。"
                + "已服+漏服+跳过+未确认=应服，未确认表示这段时间没有任何服药结果，不等于漏服");
        return data;
    }

    private Map<String, Object> brief(DoseTask task) {
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("id", task.getId());
        one.put("time", task.getDueTime() == null ? null : task.getDueTime().toString());
        one.put("medicine", task.getMedicineName());
        one.put("dosage", task.getDosage());
        one.put("status", task.getStatus());
        one.put("statusText", statusText(task.getStatus()));
        one.put("recordId", task.getRecordId());
        return one;
    }

    /** 台账状态文案，前后端与智能体共用一份 */
    public static String statusText(Integer status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case DoseTask.STATUS_PENDING -> "待服";
            case DoseTask.STATUS_TAKEN -> "已服";
            case DoseTask.STATUS_MISSED -> "漏服";
            case DoseTask.STATUS_SKIPPED -> "已跳过";
            case DoseTask.STATUS_CANCELLED -> "已取消";
            default -> "未知";
        };
    }

    /**
     * 把记录结算映射成事实事件。
     * <p>
     * 老人自述/照片确认都只能算 UNVERIFIED；照片能证明“拍过”，不能证明“吞服”。
     * 系统超时判定漏服才记 VERIFIED；家属代确认走 {@link #markManual}。
     */
    private void recordSettlementEvent(DoseTask task, VoiceRecord record, int target) {
        String eventType;
        String sourceType;
        String verification;
        double confidence;
        switch (target) {
            case DoseTask.STATUS_TAKEN -> {
                eventType = MedicationEvent.TYPE_PATIENT_REPORTED_TAKEN;
                sourceType = MedicationEvent.SOURCE_PATIENT_SELF_REPORT;
                verification = MedicationEvent.VERIFICATION_UNVERIFIED;
                String evidence = record.getEvidenceType();
                confidence = evidence != null && (evidence.contains("photo") || evidence.contains("both"))
                        ? 0.80 : 0.90;
            }
            case DoseTask.STATUS_MISSED -> {
                eventType = MedicationEvent.TYPE_MISSED_DOSE_CONFIRMED;
                sourceType = MedicationEvent.SOURCE_SYSTEM_PLAN;
                verification = MedicationEvent.VERIFICATION_VERIFIED;
                confidence = 1.00;
            }
            case DoseTask.STATUS_SKIPPED -> {
                eventType = MedicationEvent.TYPE_DOSE_SKIPPED;
                sourceType = MedicationEvent.SOURCE_PATIENT_SELF_REPORT;
                verification = MedicationEvent.VERIFICATION_UNVERIFIED;
                confidence = 0.90;
            }
            default -> {
                return;
            }
        }
        MedicationEvent event = baseEvent(task, eventType, sourceType,
                record.getId() == null ? null : String.valueOf(record.getId()),
                confidence, verification,
                "voiceStatus=" + record.getStatus() + ",evidenceType=" + record.getEvidenceType());
        event.setOperatorRole(operatorRole());
        if (MedicationEvent.VERIFICATION_VERIFIED.equals(verification)) {
            event.setVerifiedAt(LocalDateTime.now());
        }
        safeRecord(event);
    }

    private void recordEvent(DoseTask task, String eventType, String sourceType, String sourceId,
                             String operatorRole, double confidence, String verification, String detail) {
        MedicationEvent event = baseEvent(task, eventType, sourceType, sourceId,
                confidence, verification, detail);
        event.setOperatorRole(operatorRole == null ? operatorRole() : operatorRole);
        if (MedicationEvent.VERIFICATION_VERIFIED.equals(verification)) {
            event.setVerifiedAt(LocalDateTime.now());
        }
        safeRecord(event);
    }

    private MedicationEvent baseEvent(DoseTask task, String eventType, String sourceType,
                                      String sourceId, double confidence, String verification,
                                      String detail) {
        MedicationEvent event = new MedicationEvent();
        event.setElderId(task.getElderId());
        event.setPlanId(task.getPlanId());
        event.setDoseTaskId(task.getId());
        event.setMedicineName(task.getMedicineName());
        event.setDosage(task.getDosage());
        event.setEventType(eventType);
        event.setSourceType(sourceType);
        event.setSourceId(sourceId);
        event.setEventTime(LocalDateTime.now());
        event.setConfidence(confidence);
        event.setVerificationStatus(verification);
        event.setDetail(detail);
        return event;
    }

    /** 事件写入失败只告警，不影响台账结算主流程 */
    private void safeRecord(MedicationEvent event) {
        try {
            medicationEventService.record(event);
        } catch (RuntimeException e) {
            log.warn("用药事实事件写入失败，elderId={}，doseTaskId={}，eventType={}，原因={}",
                    event.getElderId(), event.getDoseTaskId(), event.getEventType(), e.getMessage());
        }
    }

    private String operatorRole() {
        String role = UserContext.getRole();
        return role == null || role.isBlank() ? "system" : role;
    }

    private DoseTask newTask(MedicationPlan plan, LocalDate day, LocalTime time, LocalDateTime now) {
        DoseTask task = new DoseTask();
        task.setElderId(plan.getElderId());
        task.setPlanId(plan.getId());
        task.setDueDate(day);
        task.setDueTime(time);
        task.setMedicineName(plan.getMedicineName());
        task.setDosage(plan.getDosage());
        task.setCriticality(DrugCatalog.criticalityOf(plan.getMedicineName()));
        task.setStatus(DoseTask.STATUS_PENDING);
        task.setSource("auto");
        task.setCreatedAt(now);
        return task;
    }

    private String slotKey(Long planId, LocalDate day, LocalTime time) {
        return planId + "|" + day + "|" + time;
    }
}
