package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.OperationIdempotency;
import com.example.ylysh.mapper.OperationIdempotencyMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Optional;

/**
 * 写操作幂等控制。
 * <p>
 * 使用「先占位、后完成」的两步法：
 * <ol>
 *   <li>{@link #claim} 以唯一键插入一条 PROCESSING 记录，重复请求拿到 null；</li>
 *   <li>业务成功后 {@link #complete} 写入结果快照；业务失败 {@link #release} 释放占位，允许重试。</li>
 * </ol>
 * 这样既不会因为网络重试产生第二次副作用，也不会把一次“没听清”的失败永久锁死。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdempotencyService {

    private static final int MAX_KEY_LENGTH = 128;

    private final OperationIdempotencyMapper mapper;

    /** 查询已有记录；没有幂等键时返回空 */
    public Optional<OperationIdempotency> find(String scope, Long actorId, String operation,
                                               Long targetId, String idempotencyKey) {
        String key = normalizeKey(idempotencyKey);
        if (key == null || actorId == null || targetId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(mapper.selectOne(Wrappers.<OperationIdempotency>lambdaQuery()
                .eq(OperationIdempotency::getScope, normalizeScope(scope))
                .eq(OperationIdempotency::getActorId, actorId)
                .eq(OperationIdempotency::getOperation, normalizeOperation(operation))
                .eq(OperationIdempotency::getTargetId, targetId)
                .eq(OperationIdempotency::getIdempotencyKey, key)
                .last("LIMIT 1")));
    }

    /**
     * 占用幂等键。返回记录ID表示本次请求获得执行权；返回 null 表示重复请求。
     */
    public Long claim(String scope, Long actorId, String operation, Long targetId, String idempotencyKey) {
        String key = normalizeKey(idempotencyKey);
        if (key == null || actorId == null || targetId == null) {
            return null;
        }
        OperationIdempotency record = new OperationIdempotency();
        record.setScope(normalizeScope(scope));
        record.setActorId(actorId);
        record.setOperation(normalizeOperation(operation));
        record.setTargetId(targetId);
        record.setIdempotencyKey(key);
        record.setStatus(OperationIdempotency.STATUS_PROCESSING);
        record.setCreatedAt(LocalDateTime.now());
        record.setUpdatedAt(LocalDateTime.now());
        try {
            mapper.insert(record);
            return record.getId();
        } catch (DuplicateKeyException e) {
            return null;
        }
    }

    /** 首次执行成功：写入结果快照，后续重复请求直接回放 */
    public void complete(Long id, String resultJson) {
        if (id == null) {
            return;
        }
        OperationIdempotency update = new OperationIdempotency();
        update.setStatus(OperationIdempotency.STATUS_SUCCESS);
        update.setResultJson(resultJson == null || resultJson.length() > 1000
                ? truncate(resultJson) : resultJson);
        update.setUpdatedAt(LocalDateTime.now());
        mapper.update(update, Wrappers.<OperationIdempotency>lambdaUpdate()
                .eq(OperationIdempotency::getId, id)
                .eq(OperationIdempotency::getStatus, OperationIdempotency.STATUS_PROCESSING));
    }

    /** 首次执行失败：释放占位，允许客户端用同一幂等键重试 */
    public void release(Long id) {
        if (id == null) {
            return;
        }
        mapper.delete(Wrappers.<OperationIdempotency>lambdaQuery()
                .eq(OperationIdempotency::getId, id)
                .eq(OperationIdempotency::getStatus, OperationIdempotency.STATUS_PROCESSING));
    }

    /** 幂等键规范化：去空白、截断到列宽；空串视为未提供 */
    public static String normalizeKey(String idempotencyKey) {
        if (idempotencyKey == null) {
            return null;
        }
        String key = idempotencyKey.trim();
        if (key.isEmpty()) {
            return null;
        }
        return key.length() > MAX_KEY_LENGTH ? key.substring(0, MAX_KEY_LENGTH) : key;
    }

    private static String normalizeScope(String scope) {
        return scope == null ? "UNKNOWN" : scope.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeOperation(String operation) {
        return operation == null ? "UNKNOWN" : operation.trim().toUpperCase(Locale.ROOT);
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 1000 ? value.substring(0, 1000) : value;
    }
}