package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 社区工单分类字典：把工单来源与业务分类集中维护，
 * 供社区端建单下拉、列表筛选与分类统计复用，避免各处硬编码来源文案。
 */
@Data
@TableName("community_ticket_category")
public class CommunityTicketCategory {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 分类名称，如「紧急呼救」「漏服干预」 */
    private String categoryName;

    /** 分类编码，全局唯一，与 community_work_order.source 对应 */
    private String categoryCode;

    /** 关联工单来源 community_work_order.source，为空表示通用分类 */
    private String source;

    /** 排序号，升序展示 */
    private Integer sortNo;

    /** 是否启用：1-启用，0-停用 */
    private Integer enabled;

    private String remark;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updateTime;

    /** 启用状态常量 */
    public static final int ENABLED = 1;
    public static final int DISABLED = 0;
}
