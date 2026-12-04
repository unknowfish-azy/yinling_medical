package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 一次工具调用的留痕：工具名带版本与风险等级，输入输出截断保存，支撑完整回放。
 */
@Data
@TableName("eda_task_step")
public class EdaTaskStep {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long taskId;

    private Integer attemptNo;

    private Integer stepNo;

    private String toolName;

    private String toolVersion;

    private String riskLevel;

    private String status;

    private String inputJson;

    private String outputJson;

    private Integer durationMs;

    private String errorCode;

    private LocalDateTime createdAt;
}
