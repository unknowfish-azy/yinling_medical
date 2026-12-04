package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 照护者负担评估 caregiver_assessment。
 * <p>
 * 量表答案以逗号分隔存字符串，不拆成 12 列：题目措辞后续可能调整，
 * 拆列会让历史分数无法解释，而整体重算只需要答案序列。
 */
@Data
@TableName("caregiver_assessment")
public class CaregiverAssessment {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long familyUserId;

    private Long elderId;

    /** 12 题答案，逗号分隔，每题 0-4 分 */
    private String answers;

    /** 总分 0-48 */
    private Integer score;

    /** low / mild / moderate / high */
    private String level;

    private String suggestions;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
