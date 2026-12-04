package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 家属通知路由：把“发给谁”和“什么内容走什么触达方式”解耦。
 * <p>
 * 同一家属可以配置多条路由，按 priority 从小到大匹配，先命中先生效。
 * event_types 与 keywords 为空表示不限制；channels 为空表示沿用该家属已启用的通道。
 */
@Data
@TableName("notify_route")
public class NotifyRoute {

    public static final String QUIET_INHERIT = "inherit";
    public static final String QUIET_BYPASS = "bypass";
    public static final String QUIET_BATCH = "batch";
    public static final String QUIET_DROP = "drop";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 家属账号ID，对应 family_user.id */
    private Long userId;

    private String name;

    /** 0-停用，1-启用 */
    private Integer enabled;

    /** 匹配优先级，数字越小越先命中 */
    private Integer priority;

    /** 事件类型，逗号分隔；空表示不限。类型取自 bizKey 前缀，如 sos、missed、geofence */
    private String eventTypes;

    /** 最低级别：info / warning / critical */
    private String minSeverity;

    /** 关键词，逗号分隔；标题或正文命中任意一个即可 */
    private String keywords;

    /** 指定通道 feishu,sms；空表示沿用该家属已启用通道 */
    private String channels;

    /** 免打扰策略：inherit / bypass / batch / drop */
    private String quietPolicy;

    /** 标题前缀，如【紧急】 */
    private String templatePrefix;

    /** 同一家属同一路由的最小发送间隔（分钟），0 表示不限制 */
    private Integer minIntervalMinutes;

    private String description;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
