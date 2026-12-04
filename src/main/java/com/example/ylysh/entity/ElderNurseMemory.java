package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 数字护士长期记忆 elder_nurse_memory。
 * 只保存少量与照护相关的偏好（称呼、提醒习惯、上次话题），不保存医疗结论。
 */
@Data
@TableName("elder_nurse_memory")
public class ElderNurseMemory {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    /** 记忆键：nickname / preferTime / lastTopic */
    private String memoryKey;

    private String memoryValue;

    private LocalDateTime updatedAt;
}
