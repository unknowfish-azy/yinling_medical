package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 模型版本记录：保存训练产物与质量门禁结论，支持一键回滚到历史版本。
 * <p>
 * {@code modelJson} 保存完整模型 JSON，回滚时无需依赖本地文件历史。
 */
@Data
@TableName("model_version")
public class ModelVersion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String version;

    /** candidate-候选，active-线上，rejected-门禁未通过，archived-历史版本 */
    private String status;

    private String algorithm;

    private String trainedAt;

    private Double auc;

    private Double aucCiLower;

    private Double aucCiUpper;

    private Double cvMeanAuc;

    private Double cvStdAuc;

    private Double recallValue;

    private Double precisionValue;

    private Double f1Value;

    private Double brierAfter;

    private Integer sampleTotal;

    private Integer samplePositives;

    private String modelJson;

    private Long trainDurationMs;

    private Long operatorId;

    private String operatorName;

    private String gateResult;

    /** 0-未通过，1-通过 */
    private Integer gatePassed;

    private String note;

    private LocalDateTime createdAt;

    private LocalDateTime activatedAt;
}
