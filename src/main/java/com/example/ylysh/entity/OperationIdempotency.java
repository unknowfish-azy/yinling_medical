package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 写操作幂等记录。
 * <p>
 * 只服务于“有副作用的写操作”：同一操作人、同一操作、同一对象、同一幂等键
 * 只允许成功执行一次。首次请求成功后把结果快照写入 {@code resultJson}，
 * 重复请求直接回放，不再推进剂次或记录状态。
 */
@Data
@TableName("operation_idempotency")
public class OperationIdempotency {

    public static final String STATUS_PROCESSING = "PROCESSING";
    public static final String STATUS_SUCCESS = "SUCCESS";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** ELDER/FAMILY/COMMUNITY */
    private String scope;

    private Long actorId;

    /** 操作类型，如 VOICE_CONFIRM/NURSE_SKIP */
    private String operation;

    /** 操作对象ID，如 voice_record.id */
    private Long targetId;

    private String idempotencyKey;

    /** PROCESSING：已占位；SUCCESS：首次成功结果已落库 */
    private String status;

    /** 首次成功结果 JSON；重复请求回放这份结果 */
    private String resultJson;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}