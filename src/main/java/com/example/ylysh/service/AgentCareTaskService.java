package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.AgentCareTask;
import com.example.ylysh.mapper.AgentCareTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 照护任务：创建、查询、完成、到期提醒与升级。
 * <p>
 * 任务只解决「家属自己要做的事」，不替代社区工单。到期前 1 小时提醒一次，
 * 逾期 2 小时升级为紧急提醒；同一任务同一阶段只通知一次（bizKey 含任务 id 与阶段）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentCareTaskService {

    private static final int REMIND_BEFORE_MINUTES = 60;
    private static final int ESCALATE_AFTER_HOURS = 2;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final AgentCareTaskMapper mapper;
    private final NotificationService notificationService;

    /**
     * 创建任务，按「分类 + 标题 + 截止日期」幂等：同一件事一天内重复说不会建两条。
     *
     * @return 任务本身；created=false 表示已存在
     */
    public Created create(Long elderId, Long userId, String title, String category,
                          LocalDateTime dueAt, String source) {
        String safeTitle = title == null || title.isBlank() ? "照护待办" : title.trim();
        if (safeTitle.length() > 200) {
            safeTitle = safeTitle.substring(0, 200);
        }
        String safeCategory = normalizeCategory(category);
        LocalDateTime due = dueAt == null ? LocalDateTime.now().plusHours(2) : dueAt;
        // 过去时间建出来的任务会立刻逾期并升级，统一给 2 小时处理窗口
        if (due.isBefore(LocalDateTime.now())) {
            due = LocalDateTime.now().plusHours(2);
        }
        String dedupe = safeCategory + ":" + safeTitle.toLowerCase() + ":" + due.toLocalDate();
        if (dedupe.length() > 120) {
            dedupe = dedupe.substring(0, 120);
        }
        AgentCareTask existing = findByDedupe(elderId, dedupe);
        if (existing != null) {
            // 已完成/已取消的同一件事再次交代：重置为待办，而不是说「已存在」把用户挡回去
            if (Integer.valueOf(AgentCareTask.STATUS_DONE).equals(existing.getStatus())
                    || Integer.valueOf(AgentCareTask.STATUS_CANCELLED).equals(existing.getStatus())) {
                AgentCareTask.assertCanTransit(existing.getStatus(), AgentCareTask.STATUS_PENDING);
                existing.setStatus(AgentCareTask.STATUS_PENDING);
                existing.setDueAt(due);
                existing.setUserId(userId);
                existing.setSource(source);
                existing.setRemindCount(0);
                existing.setLastRemindAt(null);
                existing.setCompletedAt(null);
                existing.setUpdatedAt(LocalDateTime.now());
                mapper.updateById(existing);
                return new Created(existing, true);
            }
            return new Created(existing, false);
        }
        AgentCareTask task = new AgentCareTask();
        task.setElderId(elderId);
        task.setUserId(userId);
        task.setTitle(safeTitle);
        task.setCategory(safeCategory);
        task.setDueAt(due);
        task.setStatus(AgentCareTask.STATUS_PENDING);
        task.setSource(source);
        task.setDedupeKey(dedupe);
        task.setRemindCount(0);
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        try {
            mapper.insert(task);
        } catch (DuplicateKeyException e) {
            AgentCareTask concurrent = findByDedupe(elderId, dedupe);
            if (concurrent != null) {
                return new Created(concurrent, false);
            }
            throw e;
        }
        return new Created(task, true);
    }

    /** 该老人未完成的任务，按截止时间升序 */
    public List<AgentCareTask> listActive(Long elderId) {
        if (elderId == null) {
            return List.of();
        }
        return mapper.selectList(Wrappers.<AgentCareTask>lambdaQuery()
                .eq(AgentCareTask::getElderId, elderId)
                .in(AgentCareTask::getStatus, AgentCareTask.STATUS_PENDING,
                        AgentCareTask.STATUS_REMINDED, AgentCareTask.STATUS_ESCALATED)
                .orderByAsc(AgentCareTask::getDueAt)
                .last("LIMIT 20"));
    }

    /** 标记完成；只能完成归属该老人的任务 */
    public AgentCareTask complete(Long taskId, Long elderId) {
        AgentCareTask task = mapper.selectById(taskId);
        if (task == null || !task.getElderId().equals(elderId)) {
            return null;
        }
        if (Integer.valueOf(AgentCareTask.STATUS_DONE).equals(task.getStatus())) {
            return task;
        }
        AgentCareTask.assertCanTransit(task.getStatus(), AgentCareTask.STATUS_DONE);
        task.setStatus(AgentCareTask.STATUS_DONE);
        task.setCompletedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(task);
        return task;
    }

    /** 该老人最近一条待办，用于「完成刚才那个任务」这种没有 id 的说法 */
    public AgentCareTask latestActive(Long elderId) {
        List<AgentCareTask> active = listActive(elderId);
        return active.isEmpty() ? null : active.get(0);
    }

    /**
     * 到期提醒与逾期升级。定时任务每次调用都只处理状态变化的任务，
     * 已提醒/已升级的任务不会被重复推送。
     */
    public Map<String, Object> scan() {
        LocalDateTime now = LocalDateTime.now();
        List<AgentCareTask> candidates = mapper.selectList(Wrappers.<AgentCareTask>lambdaQuery()
                .in(AgentCareTask::getStatus, AgentCareTask.STATUS_PENDING,
                        AgentCareTask.STATUS_REMINDED)
                .le(AgentCareTask::getDueAt, now.plusMinutes(REMIND_BEFORE_MINUTES))
                .orderByAsc(AgentCareTask::getDueAt)
                .last("LIMIT 200"));
        int reminded = 0;
        int escalated = 0;
        for (AgentCareTask task : candidates) {
            try {
                if (task.getDueAt() != null
                        && task.getDueAt().isBefore(now.minusHours(ESCALATE_AFTER_HOURS))) {
                    if (escalate(task)) {
                        escalated++;
                    }
                } else if (Integer.valueOf(AgentCareTask.STATUS_PENDING).equals(task.getStatus())
                        && remind(task)) {
                    reminded++;
                }
            } catch (Exception e) {
                // 单条任务通知失败不能拦住后面的任务
                log.warn("照护任务巡检失败 taskId={}：{}", task.getId(), e.getMessage());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scanned", candidates.size());
        result.put("reminded", reminded);
        result.put("escalated", escalated);
        return result;
    }

    /** 注入系统提示的待办摘要：最多 5 条，没有则返回空串 */
    public String promptLine(Long elderId) {
        List<AgentCareTask> active = listActive(elderId);
        if (active.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder("当前未完成的照护任务：\n");
        active.stream().limit(5).forEach(task ->
                text.append("- ").append(task.getTitle())
                        .append("（").append(task.getDueAt() == null ? "未定"
                                : task.getDueAt().format(TIME_FORMAT)).append("）\n"));
        return text.toString();
    }

    /** 给前端/工具的结构化视图 */
    public List<Map<String, Object>> listVo(Long elderId) {
        return listActive(elderId).stream().map(task -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", task.getId());
            row.put("title", task.getTitle());
            row.put("category", task.getCategory());
            row.put("categoryText", task.categoryText());
            row.put("dueAt", task.getDueAt());
            row.put("status", task.getStatus());
            row.put("statusText", task.statusText());
            row.put("remindCount", task.getRemindCount());
            return row;
        }).toList();
    }

    public static String normalizeCategory(String category) {
        if (category == null) {
            return AgentCareTask.CATEGORY_OTHER;
        }
        String value = category.trim().toLowerCase();
        return switch (value) {
            case AgentCareTask.CATEGORY_VISIT, AgentCareTask.CATEGORY_PURCHASE,
                 AgentCareTask.CATEGORY_VITAL, AgentCareTask.CATEGORY_MEDICATION -> value;
            default -> AgentCareTask.CATEGORY_OTHER;
        };
    }

    private boolean remind(AgentCareTask task) {
        AgentCareTask.assertCanTransit(task.getStatus(), AgentCareTask.STATUS_REMINDED);
        task.setStatus(AgentCareTask.STATUS_REMINDED);
        task.setRemindCount((task.getRemindCount() == null ? 0 : task.getRemindCount()) + 1);
        task.setLastRemindAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(task);
        notificationService.notifyElderFamily(task.getElderId(), NotificationService.SEVERITY_WARNING,
                "agent-task-remind:" + task.getId() + ":" + LocalDate.now(),
                "照护任务即将到期",
                "「" + task.getTitle() + "」将在 " + task.getDueAt().format(TIME_FORMAT) + " 到期，请及时处理。");
        return true;
    }

    private boolean escalate(AgentCareTask task) {
        if (Integer.valueOf(AgentCareTask.STATUS_ESCALATED).equals(task.getStatus())) {
            return false;
        }
        AgentCareTask.assertCanTransit(task.getStatus(), AgentCareTask.STATUS_ESCALATED);
        task.setStatus(AgentCareTask.STATUS_ESCALATED);
        task.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(task);
        notificationService.notifyElderFamily(task.getElderId(), NotificationService.SEVERITY_CRITICAL,
                "agent-task-escalate:" + task.getId(),
                "照护任务已逾期",
                "「" + task.getTitle() + "」已超过截止时间 "
                        + task.getDueAt().format(TIME_FORMAT) + "，请尽快确认处理结果。");
        return true;
    }

    private AgentCareTask findByDedupe(Long elderId, String dedupe) {
        return mapper.selectOne(Wrappers.<AgentCareTask>lambdaQuery()
                .eq(AgentCareTask::getElderId, elderId)
                .eq(AgentCareTask::getDedupeKey, dedupe)
                .last("LIMIT 1"));
    }

    /** 创建结果：任务实体 + 是否新建 */
    public record Created(AgentCareTask task, boolean created) {
    }
}
