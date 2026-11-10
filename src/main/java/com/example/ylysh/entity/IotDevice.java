package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * IoT 设备：智能药盒（box）与智能手环（band）。
 * 真实设备与网页模拟器共用同一套设备序列号与上报协议。
 */
@Data
@TableName("iot_device")
public class IotDevice {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 设备序列号 */
    private String deviceSn;

    private Long elderId;

    /** box-智能药盒，band-智能手环 */
    private String deviceType;

    private String deviceName;

    private String model;

    /** 0-离线，1-在线 */
    private Integer status;

    /** 电量百分比 */
    private Integer battery;

    private String firmware;

    /** 设备密钥：用于上报签名，只在密钥下发接口返回 */
    private String deviceSecret;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime lastSeen;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
