package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.AgentPendingAction;
import com.example.ylysh.mapper.AgentPendingActionMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 待确认写操作的持久化与幂等状态流转。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentPendingActionService {

    /** 待确认动作有效期：30 分钟 */
    private static final int EXPIRE_MINUTES = 30;

    private final AgentPendingActionMapper mapper;
    private final ObjectMapper objectMapper;

    public AgentPendingAction create(Long userId, Long elderId, String toolName,
                                     Map<String, Object> parameters) {
        AgentPendingAction action = new AgentPendingAction();
        action.setUserId(userId);
        action.setElderId(elderId);
        action.setToolName(toolName);
        action.setParameters(writeJson(parameters));
        action.setStatus("pending");
        action.setIdempotencyKey(UUID.randomUUID().toString().replace("-", ""));
        action.setCreatedAt(LocalDateTime.now());
        action.setExpiresAt(LocalDateTime.now().plusMinutes(EXPIRE_MINUTES));
        mapper.insert(action);
        return action;
    }

    public Optional<AgentPendingAction> find(Long id, Long userId) {
        if (id == null || userId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(mapper.selectOne(Wrappers.<AgentPendingAction>lambdaQuery()
                .eq(AgentPendingAction::getId, id)
                .eq(AgentPendingAction::getUserId, userId)));
    }

    public List<AgentPendingAction> listPending(Long userId) {
        return mapper.selectList(Wrappers.<AgentPendingAction>lambdaQuery()
                .eq(AgentPendingAction::getUserId, userId)
                .eq(AgentPendingAction::getStatus, "pending")
                .gt(AgentPendingAction::getExpiresAt, LocalDateTime.now())
                .orderByDesc(AgentPendingAction::getCreatedAt)
                .last("LIMIT 20"));
    }

    /**
     * 原子领取任务：只有把 pending 改为 executing 成功的调用方才能执行工具，
     * 天然实现幂等，避免重复点击造成重复派单。
     */
    public boolean claim(Long id, Long userId) {
        LocalDateTime now = LocalDateTime.now();
        int rows = mapper.update(null, Wrappers.<AgentPendingAction>lambdaUpdate()
                .eq(AgentPendingAction::getId, id)
                .eq(AgentPendingAction::getUserId, userId)
                .eq(AgentPendingAction::getStatus, "pending")
                .gt(AgentPendingAction::getExpiresAt, now)
                .set(AgentPendingAction::getStatus, "executing"));
        return rows == 1;
    }

    public void finish(Long id, String status, String summary) {
        mapper.update(null, Wrappers.<AgentPendingAction>lambdaUpdate()
                .eq(AgentPendingAction::getId, id)
                .set(AgentPendingAction::getStatus, status)
                .set(AgentPendingAction::getExecutedAt, LocalDateTime.now())
                .set(AgentPendingAction::getResultSummary, summary));
    }

    public void dismiss(Long id, Long userId) {
        mapper.update(null, Wrappers.<AgentPendingAction>lambdaUpdate()
                .eq(AgentPendingAction::getId, id)
                .eq(AgentPendingAction::getUserId, userId)
                .eq(AgentPendingAction::getStatus, "pending")
                .set(AgentPendingAction::getStatus, "dismissed")
                .set(AgentPendingAction::getExecutedAt, LocalDateTime.now()));
    }

    public Map<String, Object> readParameters(AgentPendingAction action) {
        if (action == null || action.getParameters() == null || action.getParameters().isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(action.getParameters(),
                    new TypeReference<LinkedHashMap<String, Object>>() {
                    });
        } catch (Exception e) {
            log.warn("待确认动作参数解析失败：{}", e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    public Map<String, Object> toVo(AgentPendingAction action) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", action.getId());
        item.put("elderId", action.getElderId());
        item.put("tool", action.getToolName());
        item.put("status", action.getStatus());
        item.put("createdAt", action.getCreatedAt());
        item.put("expiresAt", action.getExpiresAt());
        return item;
    }

    private String writeJson(Map<String, Object> parameters) {
        try {
            return objectMapper.writeValueAsString(parameters == null ? Map.of() : parameters);
        } catch (Exception e) {
            return "{}";
        }
    }
}
