package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 统一照护主体。
 * <p>
 * elder 是 subject_type='ELDER' 的一种，ref_id 关联既有表主键（如 elder.id），保持 1:1。
 * 既有 elder/family_user/community_user 表不被修改，旧 elder_id 路径继续可用。
 */
@Data
@TableName("care_subject")
public class CareSubject {

    public static final String TYPE_ELDER = "ELDER";
    public static final String TYPE_FAMILY = "FAMILY";
    public static final String TYPE_COMMUNITY = "COMMUNITY";
    public static final String TYPE_GUARDIAN = "GUARDIAN";
    public static final String TYPE_DEVICE = "DEVICE";

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_INACTIVE = "INACTIVE";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** ELDER/FAMILY/COMMUNITY/GUARDIAN/DEVICE */
    private String subjectType;

    /** 关联既有表主键，如 elder.id/family_user.id */
    private Long refId;

    private String displayName;

    private String avatar;

    /** ACTIVE/INACTIVE */
    private String status;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
