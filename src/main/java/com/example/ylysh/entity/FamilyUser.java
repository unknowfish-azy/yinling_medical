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
 * 家属账号。密码以 BCrypt 散列存储，序列化时忽略。
 */
@Data
@TableName("family_user")
public class FamilyUser {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 登录账号 */
    private String username;

    /** BCrypt 密码散列 */
    @JsonIgnore
    private String password;

    /** 称呼，如“大女儿” */
    private String nickname;

    /** 手机号 */
    private String phone;

    /** 隐私协议同意时间，NULL 表示尚未同意 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime privacyConsentAt;

    /** 已同意的隐私协议版本 */
    private String privacyVersion;

    /** 令牌版本号：改密/停用/强制下线时递增，使已签发的全部令牌立即失效 */
    private Integer tokenVersion;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
