package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 数据访问审计：授权判断与访问行为双留痕。
 * <p>
 * 只记录“谁在什么时候、以什么授权、访问了哪位老人的哪个数据域”，
 * 不记录具体病历内容，避免审计表本身成为敏感信息聚集地。
 */
@Data
@TableName("data_access_log")
public class DataAccessLog {

    public static final String DECISION_ALLOW = "ALLOW";
    public static final String DECISION_DENY = "DENY";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** FAMILY/COMMUNITY/ELDER/ADMIN */
    private String actorType;

    private Long actorId;

    private Long elderId;

    private String dataDomain;

    @TableField("access_action")
    private String action;

    private String resourceType;

    private String resourceId;

    /** ALLOW/DENY */
    private String decision;

    private String reason;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}