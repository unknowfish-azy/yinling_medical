package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 状态事件：只追加不更新，任何一次状态变化都能回答"谁在什么时候把它推到了哪"。
 */
@Data
@TableName("eda_task_event")
public class EdaTaskEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long taskId;

    private String fromStatus;

    private String toStatus;

    private String reason;

    private String actor;

    private LocalDateTime createdAt;
}
