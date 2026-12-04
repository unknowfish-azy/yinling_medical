package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 社区上门现场存证 community_visit_evidence。
 * <p>
 * 网格员上门处置后拍照、写说明，并把当时定位一并留下，作为工单完成的证据。
 * {@code filePath} 是服务器本地绝对路径，{@link JsonIgnore} 保证它不会随接口返回给前端——
 * 照片必须走带鉴权的读取接口，否则知道路径就能看到老人居家照片。
 */
@Data
@TableName("community_visit_evidence")
public class CommunityVisitEvidence {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long orderId;

    private Long elderId;

    private String community;

    private Long staffId;

    private String staffName;

    /** photo 照片 / note 文字说明 */
    private String kind;

    /** 照片本地绝对路径。接口不返回该字段，读图走 /evidence/{id}/file */
    @JsonIgnore
    private String filePath;

    private String note;

    private BigDecimal latitude;

    private BigDecimal longitude;

    private String address;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    /** 是否有照片，供前端决定要不要渲染缩略图（不暴露路径） */
    public boolean isHasPhoto() {
        return filePath != null && !filePath.isBlank();
    }
}
