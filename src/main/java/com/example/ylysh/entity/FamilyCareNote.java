package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 家庭照护交班备注：多家属之间同步"今天谁提醒过、需要注意什么"。
 */
@Data
@TableName("family_care_note")
public class FamilyCareNote {

    public static final String TYPE_HANDOVER = "handover";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private Long userId;

    /** handover-交班备注，note-普通备注 */
    private String noteType;

    private String content;

    private LocalDateTime createdAt;
}
