package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * IoT 事件流水：设备上报的开盒、心率、体温、跌倒、SOS、离线事件。
 */
@Data
@TableName("iot_event")
public class IotEvent {

    /** 上报来源：真实设备 */
    public static final String SOURCE_REAL = "real";
    /** 上报来源：演示数据（会隔离统计与告警链路） */
    public static final String SOURCE_DEMO = "demo";
    /** 上报来源：模拟/仿真数据（与 demo 同等处理） */
    public static final String SOURCE_SIMULATED = "simulated";

    /**
     * 不改表结构阶段，用 dedupe_note 前缀持久化「演示/模拟」来源标记，
     * 小时聚合、风险指标等统计口径据此排除；待迁移到 iot_event.source_type 列。
     */
    public static final String DEMO_NOTE_PREFIX = "[demo]";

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

    /** 事件指纹：老人 + 事件类型 + 数值分桶/时间窗，用于跨设备重复上报合并 */
    private String fingerprint;

    /** 归并到的主事件ID；自身为主事件时为空 */
    private Long canonicalId;

    /** 去重与可信度仲裁说明 */
    private String dedupeNote;

    /**
     * 上报来源标记（real/demo/simulated），由设备/模拟器上报时携带。
     * 非表字段：落库时按 {@link #DEMO_NOTE_PREFIX} 约定写入 dedupe_note，避免为演示隔离改表结构。
     */
    @TableField(exist = false)
    private String sourceType;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    /** 是否为演示/模拟来源（含 simulated 别名）。 */
    public boolean isDemoSource() {
        return isDemoSource(this.sourceType);
    }

    public static boolean isDemoSource(String sourceType) {
        if (sourceType == null) {
            return false;
        }
        String value = sourceType.trim().toLowerCase(Locale.ROOT);
        return SOURCE_DEMO.equals(value) || SOURCE_SIMULATED.equals(value);
    }
}
