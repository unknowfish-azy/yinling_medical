package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 一次执行尝试。重试新增一行，失败记录不被覆盖，便于对比第几次开始出问题。
 */
@Data
@TableName("eda_task_attempt")
public class EdaTaskAttempt {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long taskId;

    private Integer attemptNo;

    private String status;

    private String workerId;

    private Integer steps;

    private Integer modelCalls;

    private Integer costUnits;

    private String errorCode;

    private String errorMessage;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;
}
