package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 社区站内消息：工单流转、设备异常、SLA 超时等事件的持久化待办。
 * 与 SSE 实时推送互补，保证工作人员离线或刷新页面后仍能看到未处理消息。
 */
@Data
@TableName("community_notification")
public class CommunityNotification {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 接收人（community_user.id） */
    private Long userId;

    private String community;

    /** work_order/device/sla/system */
    private String type;

    private String title;

    private String content;

    private Long orderId;

    private Long elderId;

    /** 0-未读，1-已读 */
    private Integer readFlag;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
