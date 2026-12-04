package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.AgentLongMemory;
import com.example.ylysh.mapper.AgentLongMemoryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 智能体长期记忆：只在用户明确说「记住」时写入，跨会话注入系统提示。
 * <p>
 * 与 {@code ElderPreferenceService} 的分工：偏好服务负责从日常对话里抽取称呼与忌讳，
 * 这里负责用户主动交代、需要原样记住的事实。两者都注入提示，但写入门槛不同，
 * 避免系统把一句普通陈述误记成长期设定。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentLongMemoryService {

    /** 注入提示的最大条数：太多会把系统提示挤满，也不会都被用上 */
    private static final int PROMPT_LIMIT = 8;
    private static final int MAX_VALUE_LENGTH = 200;

    private final AgentLongMemoryMapper mapper;

    /**
     * 幂等写入：同一老人同一记忆键覆盖旧值，不产生重复记录。
     *
     * @param source 原始问句，可为空
     */
    public void remember(Long elderId, Long userId, String key, String value, String source) {
        if (elderId == null || key == null || key.isBlank() || value == null || value.isBlank()) {
            return;
        }
        String safeKey = key.trim().length() > 64 ? key.trim().substring(0, 64) : key.trim();
        String safeValue = value.trim();
        if (safeValue.length() > MAX_VALUE_LENGTH) {
            safeValue = safeValue.substring(0, MAX_VALUE_LENGTH);
        }
        try {
            AgentLongMemory existing = find(elderId, safeKey);
            if (existing != null) {
                existing.setMemValue(safeValue);
                existing.setSource(source);
                existing.setUserId(userId);
                existing.setUpdatedAt(LocalDateTime.now());
                mapper.updateById(existing);
                return;
            }
            AgentLongMemory record = new AgentLongMemory();
            record.setElderId(elderId);
            record.setUserId(userId);
            record.setMemKey(safeKey);
            record.setMemValue(safeValue);
            record.setSource(source);
            record.setCreatedAt(LocalDateTime.now());
            record.setUpdatedAt(LocalDateTime.now());
            mapper.insert(record);
        } catch (DuplicateKeyException e) {
            // 并发写入同一键：唯一索引兜底，改为覆盖
            AgentLongMemory existing = find(elderId, safeKey);
            if (existing != null) {
                existing.setMemValue(safeValue);
                existing.setSource(source);
                existing.setUserId(userId);
                existing.setUpdatedAt(LocalDateTime.now());
                mapper.updateById(existing);
            }
        }
    }

    /** 该老人的全部长期记忆，最近更新的在前 */
    public List<AgentLongMemory> list(Long elderId) {
        if (elderId == null) {
            return List.of();
        }
        return mapper.selectList(Wrappers.<AgentLongMemory>lambdaQuery()
                .eq(AgentLongMemory::getElderId, elderId)
                .orderByDesc(AgentLongMemory::getUpdatedAt)
                .last("LIMIT 20"));
    }

    /**
     * 注入系统提示的一段话：没有记忆时返回空串，不占提示篇幅。
     * 明确标注「只用于称呼与偏好」，避免模型把家属口述当成医疗事实。
     */
    public String promptLine(Long elderId) {
        List<AgentLongMemory> rows = list(elderId);
        if (rows.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder("家属要求长期记住的事实（仅用于称呼与沟通偏好，不能当作医疗结论）：\n");
        rows.stream().limit(PROMPT_LIMIT).forEach(row ->
                text.append("- ").append(row.getMemKey()).append("：").append(row.getMemValue()).append('\n'));
        return text.toString();
    }

    /** 给工具与前端用的结构化视图 */
    public List<Map<String, Object>> listVo(Long elderId) {
        return list(elderId).stream().map(row -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", row.getMemKey());
            item.put("value", row.getMemValue());
            item.put("updatedAt", row.getUpdatedAt());
            return item;
        }).toList();
    }

    /**
     * 从一句话里抽取「记住」的内容。只认明确表达，不做推断。
     * <p>
     * 例：「记住她不吃香菜」→ 饮食禁忌：她不吃香菜；
     * 「记住：王奶奶不喜欢开窗」→ 偏好：王奶奶不喜欢开窗。
     */
    public Optional<Entry> extract(String question) {
        if (question == null) {
            return Optional.empty();
        }
        int index = question.indexOf("记住");
        if (index < 0) {
            return Optional.empty();
        }
        String value = question.substring(index + 2).trim()
                .replaceAll("^[：:，,。；;\\s]+", "")
                .replaceAll("(?:吧|哦|呀|啊|好吗|好不好)[。！!？?]*$", "")
                .trim();
        if (value.length() < 2) {
            return Optional.empty();
        }
        if (value.length() > MAX_VALUE_LENGTH) {
            value = value.substring(0, MAX_VALUE_LENGTH);
        }
        return Optional.of(new Entry(keyOf(value), value));
    }

    /**
     * 记忆键：只做粗略归类，便于提示里分组；归不进去就放「备注」。
     */
    private String keyOf(String value) {
        if (value.contains("不吃") || value.contains("忌口") || value.contains("不能吃")
                || value.contains("饮食")) {
            return "饮食禁忌";
        }
        if (value.contains("过敏")) {
            return "过敏";
        }
        if (value.contains("叫") || value.contains("称呼")) {
            return "称呼";
        }
        if (value.contains("喜欢") || value.contains("不喜欢") || value.contains("习惯")) {
            return "偏好";
        }
        // 无明确归类时用内容摘要做键，避免所有「备注」互相覆盖
        String digest = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        digest = digest.length() > 12 ? digest.substring(0, 12) : digest;
        return "备注-" + digest;
    }

    private AgentLongMemory find(Long elderId, String key) {
        return mapper.selectOne(Wrappers.<AgentLongMemory>lambdaQuery()
                .eq(AgentLongMemory::getElderId, elderId)
                .eq(AgentLongMemory::getMemKey, key)
                .last("LIMIT 1"));
    }

    /** 抽取结果：记忆键 + 内容 */
    public record Entry(String key, String value) {
    }
}
