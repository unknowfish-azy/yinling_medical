package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 家属亲情留言 elder_family_message，由数字护士在老人端朗读。
 */
@Data
@TableName("elder_family_message")
public class ElderFamilyMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private Long familyUserId;

    private String content;

    /** 0 未读 / 1 已读 */
    private Integer readFlag;

    private LocalDateTime createdAt;

    private LocalDateTime readAt;
}
