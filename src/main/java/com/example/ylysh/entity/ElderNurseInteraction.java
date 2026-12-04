package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 数字护士交互记录 elder_nurse_interaction。
 * 用于统计意图命中率、升级次数与老人满意度，不保存原始录音。
 */
@Data
@TableName("elder_nurse_interaction")
public class ElderNurseInteraction {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private String sessionId;

    private String inputText;

    private String intent;

    private String replyText;

    /** none / warning / critical */
    private String escalateLevel;

    private Integer latencyMs;

    /** 1 不满意 / 2 一般 / 3 满意 */
    private Integer satisfaction;

    private LocalDateTime createdAt;
}
