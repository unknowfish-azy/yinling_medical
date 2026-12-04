package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 家属与社区的双向沟通会话 care_message。
 * <p>
 * 与 {@link ElderFamilyMessage} 的区别：那张表是家属单向下发、由数字护士在老人端朗读；
 * 这张表是家属与社区人员之间的双向会话，双方都能看到对方说过什么。
 * 两侧未读分开记（read_family / read_community），各自数各自的。
 */
@Data
@TableName("care_message")
public class CareMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    /** 关联工单，可为空：日常沟通不需要挂工单 */
    private Long orderId;

    private String community;

    /** family / community / system */
    private String senderRole;

    private Long senderId;

    private String senderName;

    private String content;

    private Integer readFamily;

    private Integer readCommunity;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    public boolean isFromFamily() {
        return "family".equals(senderRole);
    }

    public boolean isFromCommunity() {
        return "community".equals(senderRole);
    }
}
