package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * IoT 事件流水：设备上报的开盒、心率、体温、跌倒、SOS、离线事件。
 */
@Data
@TableName("iot_event")
public class IotEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String deviceSn;

    private Long elderId;

    /** box_open-开盒，heart_rate-心率，temp-体温，fall-跌倒，sos-呼救，offline-离线 */
    private String eventType;

    private Integer valueInt;

    private String valueText;

    /** normal/warning/danger */
    private String level;

    /** 是否已联动处理：0-否，1-是 */
    private Integer handled;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;
}
