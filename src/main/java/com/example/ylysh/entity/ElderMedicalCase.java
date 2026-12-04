package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 老人病例档案 elder_medical_case。
 * <p>
 * 这里放的是家属上传的病历原件（照片/PDF）与社区核验意见，和 {@link ElderClinical}
 * 的定位不同：后者只存剂量判断真正用到的最小字段，不存原始病历。
 * <p>
 * {@code storedPath} 是服务器本地路径，序列化时必须忽略，只通过受权限校验的下载接口取文件；
 * {@code ocrText} 是识别出的原文，含完整就诊信息，只对社区医生与管理员开放。
 */
@Data
@TableName("elder_medical_case")
public class ElderMedicalCase {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    /** 档案标题，家属填写；留空时由后端按「日期 + 医院 + 类型」拼一个 */
    private String title;

    /** outpatient / inpatient / discharge / lab / prescription / other */
    private String docType;

    private LocalDate visitDate;

    private String hospital;

    private String department;

    /** 家属填写的诊断或结论摘要，未经医护核实 */
    private String summary;

    private String note;

    private String fileName;

    /** 服务端本地绝对路径，禁止对外序列化 */
    @JsonIgnore
    private String storedPath;

    private String mimeType;

    private Long fileSize;

    /** 图片 OCR 原文；PDF 不识别，保持 null */
    @JsonIgnore
    private String ocrText;

    /** 0-未识别，1-已识别，2-识别失败 */
    private Integer ocrStatus;

    /** 0-待核验，1-已核验，2-已退回 */
    private Integer status;

    private Long reviewBy;

    private String reviewRole;

    private String reviewName;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime reviewAt;

    private String reviewNote;

    /** 社区护士/医生写的护理参考意见，不构成医嘱 */
    private String careNote;

    private Long careNoteBy;

    private String careNoteName;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime careNoteAt;

    private Long uploadedBy;

    /** family / community / admin */
    private String uploadedRole;

    private String uploadedName;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
