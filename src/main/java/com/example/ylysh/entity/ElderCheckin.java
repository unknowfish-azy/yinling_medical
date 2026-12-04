package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 老人主动报平安：老人端一键打卡，家属端实时收到状态。
 */
@Data
@TableName("elder_checkin")
public class ElderCheckin {

    public static final String MOOD_GOOD = "good";
    public static final String MOOD_NORMAL = "normal";
    public static final String MOOD_UNWELL = "unwell";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    /** good-很好，normal-一般，unwell-不舒服 */
    private String mood;

    private String note;

    /** elder-老人端，device-设备 */
    private String source;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
