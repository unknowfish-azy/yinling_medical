package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.ElderNurseMemory;
import com.example.ylysh.mapper.ElderNurseMemoryMapper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 数字护士记忆：只存称呼、提醒偏好、上次话题等轻量信息，帮助对话接得上。
 */
@Service
public class ElderNurseMemoryService extends ServiceImpl<ElderNurseMemoryMapper, ElderNurseMemory> {

    public static final String KEY_NICKNAME = "nickname";
    public static final String KEY_PREFER_TIME = "preferTime";
    public static final String KEY_LAST_TOPIC = "lastTopic";

    public Optional<String> get(Long elderId, String key) {
        if (elderId == null || !StringUtils.hasText(key)) {
            return Optional.empty();
        }
        ElderNurseMemory memory = lambdaQuery()
                .eq(ElderNurseMemory::getElderId, elderId)
                .eq(ElderNurseMemory::getMemoryKey, key)
                .one();
        return memory == null || !StringUtils.hasText(memory.getMemoryValue())
                ? Optional.empty()
                : Optional.of(memory.getMemoryValue());
    }

    public void remember(Long elderId, String key, String value) {
        if (elderId == null || !StringUtils.hasText(key) || !StringUtils.hasText(value)) {
            return;
        }
        String trimmed = value.length() > 500 ? value.substring(0, 500) : value;
        ElderNurseMemory memory = lambdaQuery()
                .eq(ElderNurseMemory::getElderId, elderId)
                .eq(ElderNurseMemory::getMemoryKey, key)
                .one();
        if (memory == null) {
            memory = new ElderNurseMemory();
            memory.setElderId(elderId);
            memory.setMemoryKey(key);
            memory.setMemoryValue(trimmed);
            memory.setUpdatedAt(LocalDateTime.now());
            save(memory);
            return;
        }
        memory.setMemoryValue(trimmed);
        memory.setUpdatedAt(LocalDateTime.now());
        updateById(memory);
    }
}
