package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 待确认的写操作（当前用于"转社区工单"）。
 * <p>
 * 写操作不随对话响应消失：落库后前端按 id 确认，服务端以原子状态流转保证幂等，
 * 刷新页面或重复点击都不会造成重复派单。
 */
@Data
@TableName("agent_pending_action")
public class AgentPendingAction {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 发起操作的家属用户 */
    private Long userId;

    /** 目标老人 */
    private Long elderId;

    /** 待执行的工具名，如 workorder.create */
    private String toolName;

    /** 工具参数（JSON 字符串） */
    private String parameters;

    /** pending / executing / executed / dismissed / expired */
    private String status;

    /** 幂等键，防止同一请求重复创建 */
    private String idempotencyKey;

    private LocalDateTime createdAt;

    private LocalDateTime expiresAt;

    private LocalDateTime executedAt;

    /** 执行结果摘要 */
    private String resultSummary;
}
