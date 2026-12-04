package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 家属通知偏好：决定紧急呼救、严重漏服等事件通过哪些通道触达。
 */
@Data
@TableName("notify_preference")
public class NotifyPreference {

    /** 与 family_user.id 一致 */
    @TableId(type = IdType.INPUT)
    private Long userId;

    /** 启用通道，逗号分隔：feishu,sms */
    private String channels;

    /** 飞书群机器人 Webhook */
    private String feishuWebhook;

    /** 接收提醒的手机号 */
    private String phone;

    /** 免打扰开始时间，HH:mm */
    private String quietStart;

    /** 免打扰结束时间，HH:mm */
    private String quietEnd;

    /** 最低推送级别：info / warning / critical */
    private String minSeverity;

    /** 每小时最多触达条数（各通道合计），0 表示不限制；critical 级不受此限制 */
    private Integer maxPerHour;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
