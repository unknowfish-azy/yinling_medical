package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 老人电子围栏：老人离开围栏范围后自动告警家属并生成社区工单。
 */
@Data
@TableName("elder_geofence")
public class ElderGeofence {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private String name;

    private BigDecimal centerLng;

    private BigDecimal centerLat;

    /** 围栏半径（米） */
    private Integer radius;

    /** 0-停用，1-启用 */
    private Integer enabled;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updateTime;
}
