package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 系统管理员：负责社区账号管理、全量审计与系统概览。
 * <p>
 * 独立于家属 / 老人 / 社区账号体系，登录后获得 role=admin 的令牌，
 * 只能访问 /api/admin/**，不允许查看或修改老人用药数据。
 */
@Data
@TableName("admin_user")
public class AdminUser {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    /** BCrypt 密码散列，序列化时忽略 */
    @JsonIgnore
    private String password;

    private String realName;

    /** 0-停用，1-启用 */
    private Integer status;

    /** 令牌版本号：改密/停用/强制下线时递增，使已签发的全部令牌立即失效 */
    private Integer tokenVersion;

    /** 最后登录时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime lastLoginAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
