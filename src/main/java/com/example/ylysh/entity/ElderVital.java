package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 家属录入的体征记录 elder_vital。
 * <p>
 * 与设备上报的心率/步数分开存放：设备数据是「被动采集」，这里是「家属主动测量」，
 * 两者口径不同，混在一张表里会让趋势图无法解释数据来源。
 */
@Data
@TableName("elder_vital")
public class ElderVital {

    public static final String TYPE_BP = "bp";
    public static final String TYPE_GLUCOSE = "glucose";
    public static final String TYPE_HEART = "heart";
    public static final String TYPE_WEIGHT = "weight";
    public static final String TYPE_SPO2 = "spo2";

    /** 数据来源：设备采集 */
    public static final String SOURCE_DEVICE = "device";
    /** 数据来源：家属录入 */
    public static final String SOURCE_FAMILY = "family";
    /** 数据来源：本人录入 */
    public static final String SOURCE_ELDER = "elder";
    /** 数据来源：系统生成 */
    public static final String SOURCE_SYSTEM = "system";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    /** bp血压 glucose血糖 heart心率 weight体重 spo2血氧 */
    private String vitalType;

    /** 收缩压，仅血压使用 */
    private Integer systolic;

    /** 舒张压，仅血压使用 */
    private Integer diastolic;

    /** 单一数值，血糖/心率/体重/血氧使用 */
    private BigDecimal value;

    private String unit;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime measuredAt;

    private Long recorderUserId;

    private String note;

    /** 数据来源（数字孪生四字段之一）：device / family / elder / system；measuredAt 已充当采集时间 */
    private String source;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
