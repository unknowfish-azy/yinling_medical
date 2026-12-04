package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 社区工单号序列：按天维护自增序号，避免并发建单时 count+1 生成重复单号。
 */
@Data
@TableName("community_work_order_seq")
public class CommunityWorkOrderSeq {

    /** 日期 yyyyMMdd */
    @TableId
    private String seqDay;

    private Integer seq;

    private LocalDateTime updatedAt;
}
