package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * EDA 任务主表：一次用户请求对应一行，状态只前进；重试记在 {@link EdaTaskAttempt}。
 */
@Data
@TableName("eda_task")
public class EdaTask {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String taskNo;

    private String requestId;

    private String traceId;

    private String scene;

    private Long userId;

    private Long elderId;

    private String question;

    private String inputJson;

    private String status;

    private Integer priority;

    private Integer attemptCount;

    private Integer maxAttempts;

    private Integer timeoutSeconds;

    private Integer stepCount;

    private String planJson;

    private String resultJson;

    private BigDecimal reward;

    private String costJson;

    private String errorCode;

    private String errorMessage;

    private String idempotencyKey;

    private String plannerMode;

    private String configVersion;

    /** 恢复执行时的起始步骤号，1 表示从头开始 */
    private Integer resumeStep;

    /** 该步骤是否已获人工确认 */
    private Integer resumeConfirmed;

    private String workerId;

    private LocalDateTime leaseUntil;

    private LocalDateTime nextRunAt;

    private LocalDateTime createdAt;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    private LocalDateTime updatedAt;
}
