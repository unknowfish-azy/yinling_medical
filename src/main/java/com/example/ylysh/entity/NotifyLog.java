package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 通知发送日志：按 (业务键, 通道, 接收人) 去重，失败也留痕，便于排查与演示。
 */
@Data
@TableName("notify_log")
public class NotifyLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    /** feishu / sms */
    private String channel;

    /** 业务唯一键，如 sos:12、missed:88、agent-alert:5 */
    private String bizKey;

    private String title;

    private String content;

    /** 1-成功 0-失败 2-跳过或模拟 */
    private Integer status;

    private String reason;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
