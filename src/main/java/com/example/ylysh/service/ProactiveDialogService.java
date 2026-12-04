package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.agent.ProactiveDialogComposer;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AgentProactiveDialog;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.mapper.AgentProactiveDialogMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 主动对话：巡检发现风险后，由系统先开口，家属再决定怎么接。
 * <p>
 * 解决的是「预警只躺在面板里没人点」的问题：通知负责触达，这段对话负责让人愿意回话。
 * 开场白里的数字全部来自巡检时的计算结果（见 {@link ProactiveDialogComposer}），
 * 快捷回复点下去就是一次普通提问，走 {@code /api/agent/chat} 的完整链路。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProactiveDialogService {

    /** 每次最多返回几条未读，避免一次堆一屏 */
    private static final int MAX_UNREAD = 5;

    private final AgentProactiveDialogMapper dialogMapper;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final EventStreamService eventStreamService;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 巡检命中风险后，为每位已绑定家属各开一段对话。
     * 唯一键 {@code (elder_id, user_id, trigger_type, create_date)} 保证一天只开一次，重复巡检不会刷屏。
     *
     * @return 实际新建的条数
     */
    public int openForElder(Elder elder, Map<String, Object> risk, long missed,
                            String triggerType, Long alertId) {
        if (elder == null || elder.getId() == null) {
            return 0;
        }
        List<Long> userIds = familyElderService.userIdsOfElder(elder.getId());
        if (userIds == null || userIds.isEmpty()) {
            return 0;
        }
        ProactiveDialogComposer.Composed composed =
                ProactiveDialogComposer.compose(elder.getName(), risk, missed);
        String suggestions = writeJson(composed.suggestions());

        LocalDate today = LocalDate.now();
        LocalDateTime now = LocalDateTime.now();
        int created = 0;
        for (Long userId : userIds) {
            AgentProactiveDialog dialog = new AgentProactiveDialog();
            dialog.setElderId(elder.getId());
            dialog.setUserId(userId);
            dialog.setTriggerType(triggerType == null ? AgentProactiveDialog.TRIGGER_MORNING_REVIEW : triggerType);
            dialog.setSeverity(composed.severity());
            dialog.setTitle(composed.title());
            dialog.setContent(composed.content());
            dialog.setFacts(composed.facts());
            dialog.setSuggestions(suggestions);
            dialog.setRefId(alertId);
            dialog.setStatus(AgentProactiveDialog.STATUS_UNREAD);
            dialog.setCreateDate(today);
            dialog.setCreatedAt(now);
            try {
                dialogMapper.insert(dialog);
                created++;
                eventStreamService.publishToUser(userId, "proactive-dialog", toVo(dialog, elder.getName()));
            } catch (DuplicateKeyException e) {
                // 当天已经开过：保留第一次的内容，不覆盖已读状态
                log.debug("主动对话当天已存在，跳过：elderId={}，userId={}", elder.getId(), userId);
            }
        }
        if (created > 0) {
            log.info("主动对话已发起：elderId={}，家属 {} 位，标题《{}》", elder.getId(), created, composed.title());
        }
        return created;
    }

    /** 当前家属的未读主动对话，最多 {@link #MAX_UNREAD} 条 */
    public List<Map<String, Object>> unread() {
        Long userId = UserContext.getUserId();
        List<AgentProactiveDialog> rows = dialogMapper.selectList(
                Wrappers.<AgentProactiveDialog>lambdaQuery()
                        .eq(AgentProactiveDialog::getUserId, userId)
                        .eq(AgentProactiveDialog::getStatus, AgentProactiveDialog.STATUS_UNREAD)
                        .orderByDesc(AgentProactiveDialog::getCreatedAt)
                        .last("LIMIT " + MAX_UNREAD));
        return toVoList(rows);
    }

    /** 未读数，给前端角标用 */
    public int unreadCount() {
        Long userId = UserContext.getUserId();
        Long count = dialogMapper.selectCount(Wrappers.<AgentProactiveDialog>lambdaQuery()
                .eq(AgentProactiveDialog::getUserId, userId)
                .eq(AgentProactiveDialog::getStatus, AgentProactiveDialog.STATUS_UNREAD));
        return count == null ? 0 : count.intValue();
    }

    /**
     * 标记已读。家属打开对话面板时调用，避免同一句开场白反复出现。
     * <p>
     * 只按 {@code status=未读} 条件更新：整实体 updateById 会把并发发生的「已回复」
     * 覆盖回「已读」，家属回完话角标又亮起来。
     */
    public Map<String, Object> markRead(Long id) {
        AgentProactiveDialog dialog = requireOwned(id);
        if (Integer.valueOf(AgentProactiveDialog.STATUS_UNREAD).equals(dialog.getStatus())) {
            LocalDateTime now = LocalDateTime.now();
            dialogMapper.update(null, Wrappers.<AgentProactiveDialog>lambdaUpdate()
                    .eq(AgentProactiveDialog::getId, id)
                    .eq(AgentProactiveDialog::getStatus, AgentProactiveDialog.STATUS_UNREAD)
                    .set(AgentProactiveDialog::getStatus, AgentProactiveDialog.STATUS_READ)
                    .set(AgentProactiveDialog::getReadAt, now));
            dialog.setStatus(AgentProactiveDialog.STATUS_READ);
            dialog.setReadAt(now);
        }
        return toVo(dialog, elderName(dialog.getElderId()));
    }

    /**
     * 家属回话了：记「已回复」，这条对话不再出现在未读里。
     * 回复内容本身照常走 {@code /api/agent/chat}，会单独落会话记忆与审计。
     */
    public Map<String, Object> markReplied(Long id) {
        AgentProactiveDialog dialog = requireOwned(id);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime readAt = dialog.getReadAt() == null ? now : dialog.getReadAt();
        // 条件更新只放行「未读/已读」，已忽略或已回复的不再改动，避免重复计数
        dialogMapper.update(null, Wrappers.<AgentProactiveDialog>lambdaUpdate()
                .eq(AgentProactiveDialog::getId, id)
                .in(AgentProactiveDialog::getStatus,
                        AgentProactiveDialog.STATUS_UNREAD, AgentProactiveDialog.STATUS_READ)
                .set(AgentProactiveDialog::getStatus, AgentProactiveDialog.STATUS_REPLIED)
                .set(AgentProactiveDialog::getRepliedAt, now)
                .set(AgentProactiveDialog::getReadAt, readAt));
        dialog.setStatus(AgentProactiveDialog.STATUS_REPLIED);
        dialog.setRepliedAt(now);
        dialog.setReadAt(readAt);
        auditLogService.record("agent.proactive.reply", "elder", dialog.getElderId(),
                "家属回复主动对话：" + dialog.getTitle(), dialog.getElderId());
        return toVo(dialog, elderName(dialog.getElderId()));
    }

    /** 忽略：家属不想被这句话打扰，当天不再展示 */
    public Map<String, Object> dismiss(Long id) {
        AgentProactiveDialog dialog = requireOwned(id);
        dialogMapper.update(null, Wrappers.<AgentProactiveDialog>lambdaUpdate()
                .eq(AgentProactiveDialog::getId, id)
                .in(AgentProactiveDialog::getStatus,
                        AgentProactiveDialog.STATUS_UNREAD, AgentProactiveDialog.STATUS_READ)
                .set(AgentProactiveDialog::getStatus, AgentProactiveDialog.STATUS_DISMISSED));
        dialog.setStatus(AgentProactiveDialog.STATUS_DISMISSED);
        return toVo(dialog, elderName(dialog.getElderId()));
    }

    /**
     * 最近的主动对话（含已读），用于「主动关怀」历史回看。
     */
    public List<Map<String, Object>> recent(int limit) {
        Long userId = UserContext.getUserId();
        int size = Math.max(1, Math.min(limit, 30));
        List<AgentProactiveDialog> rows = dialogMapper.selectList(
                Wrappers.<AgentProactiveDialog>lambdaQuery()
                        .eq(AgentProactiveDialog::getUserId, userId)
                        .orderByDesc(AgentProactiveDialog::getCreatedAt)
                        .last("LIMIT " + size));
        return toVoList(rows);
    }

    // ------------------------------------------------------------------

    private AgentProactiveDialog requireOwned(Long id) {
        AgentProactiveDialog dialog = id == null ? null : dialogMapper.selectById(id);
        if (dialog == null) {
            throw new IllegalArgumentException("主动对话不存在");
        }
        if (!UserContext.getUserId().equals(dialog.getUserId())) {
            auditLogService.record("agent.proactive.denied", "elder", dialog.getElderId(),
                    "越权操作他人主动对话", dialog.getElderId());
            throw new IllegalStateException("无权操作该对话");
        }
        return dialog;
    }

    private List<Map<String, Object>> toVoList(List<AgentProactiveDialog> rows) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (rows == null || rows.isEmpty()) {
            return list;
        }
        // 一次批量取老人姓名：逐条 selectById 在「最近 30 条」时就是 30 次查询
        Map<Long, String> names = elderNames(rows);
        for (AgentProactiveDialog row : rows) {
            list.add(toVo(row, names.getOrDefault(row.getElderId(), "老人")));
        }
        return list;
    }

    private Map<Long, String> elderNames(List<AgentProactiveDialog> rows) {
        List<Long> ids = rows.stream()
                .map(AgentProactiveDialog::getElderId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new LinkedHashMap<>();
        for (Elder elder : elderService.listByIds(ids)) {
            names.put(elder.getId(), elder.getName() == null ? "老人" : elder.getName());
        }
        return names;
    }

    private String elderName(Long elderId) {
        Elder elder = elderId == null ? null : elderService.getById(elderId);
        return elder == null ? "老人" : elder.getName();
    }

    private Map<String, Object> toVo(AgentProactiveDialog dialog, String elderName) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", dialog.getId());
        vo.put("elderId", dialog.getElderId());
        vo.put("elderName", elderName);
        vo.put("triggerType", dialog.getTriggerType());
        vo.put("severity", dialog.getSeverity());
        vo.put("title", dialog.getTitle());
        vo.put("content", dialog.getContent());
        vo.put("facts", dialog.getFacts());
        vo.put("suggestions", readList(dialog.getSuggestions()));
        vo.put("refId", dialog.getRefId());
        vo.put("status", dialog.getStatus());
        vo.put("createdAt", dialog.getCreatedAt() == null ? null
                : dialog.getCreatedAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
        return vo;
    }

    private String writeJson(List<String> suggestions) {
        try {
            return objectMapper.writeValueAsString(suggestions == null ? List.of() : suggestions);
        } catch (Exception e) {
            log.warn("快捷回复序列化失败，降级为空：{}", e.getMessage());
            return "[]";
        }
    }

    private List<String> readList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }
}
