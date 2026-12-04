package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 智能体主动对话：系统先开口，家属再决定怎么接。
 * <p>
 * 与通知的差别在于「可对话」：开场白里的每个数字都能在 {@code facts} 里找到来源，
 * {@code suggestions} 是可点的快捷回复，点下去就变成一次正常的智能体提问。
 */
@Data
@TableName("agent_proactive_dialog")
public class AgentProactiveDialog {

    public static final int STATUS_UNREAD = 0;
    public static final int STATUS_READ = 1;
    public static final int STATUS_REPLIED = 2;
    public static final int STATUS_DISMISSED = 3;

    public static final String TRIGGER_MORNING_REVIEW = "morning_review";
    public static final String TRIGGER_MANUAL = "manual";
    /** 当日增量巡检：上午 10 点后新出现的风险事件，当天就能出处置卡 */
    public static final String TRIGGER_EVENT_ALERT = "event_alert";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private Long userId;

    /** 触发场景：morning_review / manual */
    private String triggerType;

    /** info / warning / critical */
    private String severity;

    private String title;

    /** 开场白，第一人称，数字全部来自工具计算结果 */
    private String content;

    /** 依据清单，回答「你凭什么这么说」 */
    private String facts;

    /** 快捷回复，JSON 数组字符串 */
    private String suggestions;

    /** 关联的 agent_alert.id */
    private Long refId;

    /** 0 未读 1 已读 2 已回复 3 已忽略 */
    private Integer status;

    private LocalDate createDate;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime readAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime repliedAt;
}
