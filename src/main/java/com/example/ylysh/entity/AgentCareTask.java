package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 智能体照护任务：复诊、购药、测量、服药等需要「过一会儿再做」的事情。
 * <p>
 * 与社区工单不同，任务默认由家属自己完成；到期未完成才提醒、升级，
 * 只有高风险或家属明确要求时才转工单。
 */
@Data
@TableName("agent_care_task")
public class AgentCareTask {

    public static final int STATUS_PENDING = 0;
    public static final int STATUS_REMINDED = 1;
    public static final int STATUS_DONE = 2;
    public static final int STATUS_ESCALATED = 3;
    public static final int STATUS_CANCELLED = 4;

    public static final String CATEGORY_VISIT = "visit";
    public static final String CATEGORY_PURCHASE = "purchase";
    public static final String CATEGORY_VITAL = "vital";
    public static final String CATEGORY_MEDICATION = "medication";
    public static final String CATEGORY_OTHER = "other";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private Long userId;

    private String title;

    private String category;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime dueAt;

    /** 0待办 1已提醒 2已完成 3已升级 4已取消 */
    private Integer status;

    private String source;

    private String dedupeKey;

    private Integer remindCount;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime lastRemindAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime completedAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    public String statusText() {
        return switch (status == null ? STATUS_PENDING : status) {
            case STATUS_REMINDED -> "已提醒";
            case STATUS_DONE -> "已完成";
            case STATUS_ESCALATED -> "已升级";
            case STATUS_CANCELLED -> "已取消";
            default -> "待办";
        };
    }

    public String categoryText() {
        return switch (category == null ? CATEGORY_OTHER : category) {
            case CATEGORY_VISIT -> "复诊";
            case CATEGORY_PURCHASE -> "购药";
            case CATEGORY_VITAL -> "测量";
            case CATEGORY_MEDICATION -> "服药";
            default -> "其他";
        };
    }

    /** 终态：已完成/已取消 */
    public static boolean isTerminal(Integer status) {
        return status != null
                && (status == STATUS_DONE || status == STATUS_CANCELLED);
    }

    /**
     * 任务状态流转：只前进、不回退。
     * <p>待办可转已提醒/已完成/已升级/已取消；已提醒可转已完成/已升级/已取消；
     * 已升级可转已完成/已取消；已完成/已取消为终态，仅显式重试（同一件事再次交代）回到待办。
     */
    public static boolean canTransit(Integer from, Integer to) {
        if (from == null || to == null) {
            return false;
        }
        if (from.equals(to)) {
            return true;
        }
        return switch (from) {
            case STATUS_PENDING -> to == STATUS_REMINDED || to == STATUS_DONE
                    || to == STATUS_ESCALATED || to == STATUS_CANCELLED;
            case STATUS_REMINDED -> to == STATUS_DONE || to == STATUS_ESCALATED || to == STATUS_CANCELLED;
            case STATUS_ESCALATED -> to == STATUS_DONE || to == STATUS_CANCELLED;
            case STATUS_DONE, STATUS_CANCELLED -> to == STATUS_PENDING;
            default -> false;
        };
    }

    public static void assertCanTransit(Integer from, Integer to) {
        if (!canTransit(from, to)) {
            throw new IllegalStateException("照护任务状态不允许从 " + from + " 变更为 " + to);
        }
    }
}
