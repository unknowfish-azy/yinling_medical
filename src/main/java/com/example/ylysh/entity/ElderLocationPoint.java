package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 老人定位点：智能手环、老人手机或网页模拟器上报的原始坐标。
 */
@Data
@TableName("elder_location_point")
public class ElderLocationPoint {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    /** 来源设备序列号，老人端网页上报时为 ELDER-APP */
    private String deviceSn;

    /** 经度（GCJ-02） */
    private BigDecimal lng;

    /** 纬度（GCJ-02） */
    private BigDecimal lat;

    /** 定位精度（米） */
    private Integer accuracy;

    /** 速度（米/秒） */
    private BigDecimal speed;

    /** gps/wifi/lbs/manual */
    private String source;

    private String address;

    private Integer battery;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime recordTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;
}
