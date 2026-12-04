package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 统一屏蔽规则：同一套规则作用于事件入库、通知发送与失败重试三个环节。
 * <p>
 * scope 支持：
 * all                 全部事件
 * event:box_open      仅指定事件类型
 * device:SN20240001   仅指定设备
 * elder:12            仅指定老人
 */
@Data
@TableName("notify_block_rule")
public class NotifyBlockRule {

    public static final String MODE_KEYWORD = "keyword";
    public static final String MODE_REGEX = "regex";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 关键词或正则表达式 */
    private String pattern;

    /** keyword-关键词包含，regex-正则 */
    private String mode;

    /** 生效范围：all / event:xxx / device:xxx / elder:123 */
    private String scope;

    /** 0-停用，1-启用 */
    private Integer enabled;

    /** 命中说明，写进通知日志便于追溯 */
    private String note;

    /** 累计命中次数 */
    private Long hitCount;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime lastHitAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
