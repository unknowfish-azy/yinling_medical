package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 老人定位隐私设置：是否允许上报、定位点保留天数与授权信息。
 */
@Data
@TableName("elder_location_setting")
public class ElderLocationSetting {

    /** 老人ID 即主键 */
    @TableId(type = IdType.INPUT)
    private Long elderId;

    /** 0-关闭定位，1-允许定位 */
    private Integer enabled;

    private Integer retainDays;

    /** 授权人：家属或老人本人 */
    private String consentBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime consentTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updateTime;
}
