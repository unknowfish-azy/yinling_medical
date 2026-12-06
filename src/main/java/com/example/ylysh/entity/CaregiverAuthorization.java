package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 照护数据域授权。
 * <p>
 * 授权到「被授权人 + 老人 + 数据域 + 操作 + 有效期」，
 * 不允许仅凭“家属”或“社区工作人员”角色默认放开敏感数据。
 */
@Data
@TableName("caregiver_authorization")
public class CaregiverAuthorization {

    public static final String TYPE_FAMILY = "FAMILY";
    public static final String TYPE_COMMUNITY = "COMMUNITY";

    public static final String DOMAIN_MEDICATION = "MEDICATION";
    public static final String DOMAIN_RECORD = "RECORD";
    public static final String DOMAIN_LOCATION = "LOCATION";
    public static final String DOMAIN_PHOTO = "PHOTO";
    public static final String DOMAIN_HEALTH = "HEALTH";
    public static final String DOMAIN_RISK = "RISK";

    public static final String ACTION_READ = "READ";
    public static final String ACTION_WRITE = "WRITE";

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_REVOKED = "REVOKED";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** FAMILY/COMMUNITY */
    private String granteeType;

    private Long granteeId;

    private Long elderId;

    /** 见本类常量：MEDICATION/RECORD/LOCATION/PHOTO/HEALTH/RISK */
    private String dataDomain;

    /** READ/WRITE */
    @TableField("access_action")
    private String action;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime validFrom;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime validUntil;

    private Long grantedBy;

    /** ACTIVE/REVOKED */
    private String status;

    private String remark;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}