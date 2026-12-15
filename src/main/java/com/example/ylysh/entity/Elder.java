package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 老人信息。
 */
@Data
@TableName("elder")
public class Elder {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 姓名 */
    private String name;

    /** 年龄 */
    private Integer age;

    /** 联系电话 */
    private String phone;

    /** 所属社区，用于社区端数据隔离 */
    private String community;

    /** 家庭住址经度（GCJ-02），作为离家距离与电子围栏的基准点 */
    private BigDecimal homeLng;

    /** 家庭住址纬度（GCJ-02） */
    private BigDecimal homeLat;

    /** 家庭住址文字描述 */
    private String homeAddress;

    /** 老人端登录账号 */
    private String username;

    /** 老人端登录密码（BCrypt 散列），序列化时忽略 */
    @JsonIgnore
    private String password;

    /** 家属绑定码：家属须凭码申请绑定，避免全量老人名单泄露；序列化时忽略，由专用接口返回 */
    @JsonIgnore
    private String bindCode;

    /** 令牌版本号：改密/停用/强制下线时递增，使已签发的全部令牌立即失效 */
    private Integer tokenVersion;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
