package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * IoT 上报随机数：设备每次上报携带唯一 nonce，落库去重以拦截重放攻击。
 */
@Data
@TableName("iot_report_nonce")
public class IotReportNonce {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String deviceSn;

    private String nonce;

    private LocalDateTime createTime;
}
