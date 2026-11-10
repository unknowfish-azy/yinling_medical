package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 家属与老人的绑定关系（多对多）。
 */
@Data
@TableName("family_elder")
public class FamilyElder {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long elderId;

    /** 关系，如 女儿/儿子 */
    private String relation;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}
