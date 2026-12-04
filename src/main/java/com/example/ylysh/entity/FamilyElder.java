package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 家属与老人的绑定关系（多对多）。
 * <p>
 * 第一位绑定者为 primary（主联系人），后续家属需经主联系人确认后生效；
 * 解绑进入 unbinding 冷静期，期间可由本人撤销。
 */
@Data
@TableName("family_elder")
public class FamilyElder {

    public static final String ROLE_PRIMARY = "primary";
    public static final String ROLE_MEMBER = "member";
    public static final String ROLE_VIEWER = "viewer";

    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_UNBINDING = "unbinding";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long elderId;

    /** 关系，如 女儿/儿子 */
    private String relation;

    /** primary-主联系人，member-普通成员，viewer-只读成员 */
    private String role;

    /** active-生效，pending-待确认，unbinding-解绑冷静期 */
    private String status;

    /** 紧急联系人优先级，1 为第一联系人 */
    private Integer priority;

    /** 是否当前值班 */
    private Integer onDuty;

    /** 发起邀请的家属ID */
    private Long invitedBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime confirmedAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime unbindEffectiveAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
