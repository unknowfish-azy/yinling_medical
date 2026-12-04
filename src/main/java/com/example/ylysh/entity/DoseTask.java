package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * 应服剂次台账 dose_task。
 * <p>
 * 一条 = 某位老人在某个时间点「本该服用一次药」。它和 {@link MedicationPlan} 的区别是：
 * 计划描述"以后每天都这样"，台账描述"这一天这一顿实际怎么算"。
 * 老人改服药时间、停用某个药、临时加一次，都只影响之后的台账，历史分母不会被追溯改写。
 */
@Data
@TableName("dose_task")
public class DoseTask {

    /** 待服：还没到点，或到了点还没有结果 */
    public static final int STATUS_PENDING = 0;
    /** 已服：老人确认（语音/照片/家属代确认） */
    public static final int STATUS_TAKEN = 1;
    /** 漏服：超时未确认，被分级告警判定 */
    public static final int STATUS_MISSED = 2;
    /** 已跳过：老人主动表示今天不吃（如医嘱停药） */
    public static final int STATUS_SKIPPED = 3;
    /** 已取消：计划停用/删除后，未来剂次不再计入应服 */
    public static final int STATUS_CANCELLED = 4;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    /** 来源计划；计划删除后仍保留，便于回溯"这顿是哪个计划开的" */
    private Long planId;

    @JsonFormat(pattern = "yyyy-MM-dd")
    private LocalDate dueDate;

    @JsonFormat(pattern = "HH:mm:ss")
    private LocalTime dueTime;

    /** 药名快照：计划改名后历史台账不跟着变 */
    private String medicineName;

    private String dosage;

    /** L1/L2/L3 */
    private String criticality;

    /** 见本类常量：0 待服 / 1 已服 / 2 漏服 / 3 已跳过 / 4 已取消 */
    private Integer status;

    /** auto=计划物化，manual=手工补录 */
    private String source;

    /** 关联的语音/照片记录 */
    private Long recordId;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    /** 是否计入应服分母：只有取消的不算，跳过仍算应服（主动放弃也算一次决策） */
    public boolean countsAsDue() {
        return status == null || status != STATUS_CANCELLED;
    }

    /** 终态：已服/已跳过/已取消都不再变更 */
    public static boolean isTerminal(Integer status) {
        return status != null
                && (status == STATUS_TAKEN || status == STATUS_SKIPPED || status == STATUS_CANCELLED);
    }

    /**
     * 剂次状态流转：只前进、不回退。
     * <p>待服可转已服/漏服/已跳过/已取消；漏服只能被人工补记为已服/已跳过；
     * 已服、已跳过、已取消为终态。
     */
    public static boolean canTransit(Integer from, Integer to) {
        if (from == null || to == null || from.equals(to)) {
            return false;
        }
        return switch (from) {
            case STATUS_PENDING -> to == STATUS_TAKEN || to == STATUS_MISSED
                    || to == STATUS_SKIPPED || to == STATUS_CANCELLED;
            case STATUS_MISSED -> to == STATUS_TAKEN || to == STATUS_SKIPPED;
            default -> false;
        };
    }

    /** 状态变更前校验，不合法直接抛错，避免把终态剂次改回进行中 */
    public static void assertCanTransit(Integer from, Integer to) {
        if (!canTransit(from, to)) {
            throw new IllegalStateException("剂次状态不允许从 " + from + " 变更为 " + to);
        }
    }
}
