package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.CommunityVisitEvidence;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;
import java.util.List;

/**
 * 社区上门现场存证：照片、文字说明与定位。
 * <p>
 * 照片只落本地目录，不映射为静态资源；读取统一走 {@link #fileOf(Long)}，
 * 由调用方先做权限校验，避免知道路径就能看到老人居家照片。
 */
public interface VisitEvidenceService extends IService<CommunityVisitEvidence> {

    /**
     * 保存一条存证。照片可选（只写文字说明时传 null）。
     *
     * @return 落库后的存证；照片不合规或写入失败时抛 {@link IllegalArgumentException}
     */
    CommunityVisitEvidence save(Long orderId, Long elderId, String community,
                                Long staffId, String staffName,
                                MultipartFile photo, String note,
                                Double latitude, Double longitude, String address);

    /** 按工单列出存证，时间正序 */
    List<CommunityVisitEvidence> listByOrder(Long orderId);

    /** 按老人列出存证，时间倒序（最新的在前），供家属端与 360° 视图 */
    List<CommunityVisitEvidence> listByElder(Long elderId, int limit);

    /** 取照片文件；不存在或该条只有文字说明时返回 null */
    Path fileOf(Long evidenceId);

    /** 老人最近一次带照片的存证，用于老人 360° 展示「最近一次上门留痕」 */
    CommunityVisitEvidence latestPhotoOf(Long elderId);
}
