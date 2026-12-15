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
 * 社区工作人员：网格员（grid）与社区医生（doctor）。
 * <p>
 * 独立于家属账号体系，登录后获得 role=community 的令牌，只能访问社区工作台接口。
 */
@Data
@TableName("community_user")
public class CommunityUser {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    /** BCrypt 密码散列，序列化时忽略 */
    @JsonIgnore
    private String password;

    /** 真实姓名 */
    private String realName;

    /** 角色：grid-网格员，doctor-社区医生 */
    private String role;

    /** 所属社区 */
    private String community;

    private String phone;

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
