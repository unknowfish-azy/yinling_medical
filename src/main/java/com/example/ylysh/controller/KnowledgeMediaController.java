package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.multimodal.MediaAssetService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * 多模态知识素材管理：图片 / 音频 / 视频上传、列表、详情、重试与删除。
 * <p>
 * 全部挂在 {@code /api/admin/knowledge/media} 下，由 {@code AuthInterceptor} 统一强制管理员身份；
 * 与 {@link KnowledgeRagController} 完全分开——文本知识库接口一行未改，多模态是叠加能力。
 * <p>
 * 上传是<b>异步</b>的：接口只做校验与登记并返回 {@code status=PENDING}，
 * 抽帧 / OCR / ASR 在后台跑，管理端通过列表与详情里的状态与原因感知结果。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class KnowledgeMediaController {

    private final MediaAssetService mediaAssetService;
    private final AuditLogService auditLogService;
    private final AdminUserService adminUserService;

    /** 上传媒体素材；校验失败返回可直接展示的中文文案 */
    @PostMapping("/api/admin/knowledge/media")
    public Result<Map<String, Object>> upload(@RequestParam("file") MultipartFile file,
                                              @RequestParam(value = "title", required = false) String title,
                                              @RequestParam(value = "note", required = false) String note) {
        String operatorName = operatorName();
        MediaAssetService.UploadOutcome outcome = mediaAssetService.upload(
                file, title, note, UserContext.getUserId(), operatorName);
        if (!outcome.accepted()) {
            auditLogService.record("knowledge.media.upload.reject", "knowledge_media_asset", null,
                    "校验失败：" + outcome.message());
            return Result.fail(outcome.message());
        }
        Object assetId = outcome.asset().get("id");
        auditLogService.record("knowledge.media.upload", "knowledge_media_asset", assetId,
                "上传 " + outcome.asset().get("fileName")
                        + "（" + outcome.asset().get("mediaKind") + "）"
                        + (outcome.duplicated() ? "，命中同内容去重" : ""));
        return Result.ok(outcome.asset());
    }

    /** 素材列表：可按状态与媒体类型过滤 */
    @GetMapping("/api/admin/knowledge/media")
    public Result<Map<String, Object>> list(@RequestParam(value = "status", required = false) String status,
                                            @RequestParam(value = "kind", required = false) String kind,
                                            @RequestParam(value = "page", defaultValue = "1") int page,
                                            @RequestParam(value = "size", defaultValue = "20") int size) {
        return Result.ok(mediaAssetService.list(status, kind, page, size));
    }

    /** 素材详情：含抽取文本、切片概况与每片是否有向量 */
    @GetMapping("/api/admin/knowledge/media/{id}")
    public Result<Map<String, Object>> detail(@PathVariable("id") Long id) {
        Map<String, Object> data = mediaAssetService.detail(id);
        if (data == null) {
            return Result.fail("媒体素材不存在");
        }
        return Result.ok(data);
    }

    /** 重新处理：补齐 OCR / ASR 凭证或安装 ffmpeg 之后重跑抽取 */
    @PostMapping("/api/admin/knowledge/media/{id}/reprocess")
    public Result<Map<String, Object>> reprocess(@PathVariable("id") Long id) {
        if (!mediaAssetService.reprocess(id)) {
            return Result.fail("媒体素材不存在");
        }
        auditLogService.record("knowledge.media.reprocess", "knowledge_media_asset", id, "手动重新处理");
        return Result.ok(Map.of("id", id, "status", MediaAssetService.STATUS_PENDING));
    }

    /** 删除素材：磁盘文件、切片与记录一并清理 */
    @DeleteMapping("/api/admin/knowledge/media/{id}")
    public Result<Map<String, Object>> delete(@PathVariable("id") Long id) {
        if (!mediaAssetService.delete(id)) {
            return Result.fail("媒体素材不存在");
        }
        auditLogService.record("knowledge.media.delete", "knowledge_media_asset", id, "删除媒体素材");
        return Result.ok(Map.of("id", id, "deleted", true));
    }

    /** 统计：各类型 / 各状态数量，以及 ffmpeg 与向量库是否可用 */
    @GetMapping("/api/admin/knowledge/media/stats")
    public Result<Map<String, Object>> stats() {
        return Result.ok(mediaAssetService.stats());
    }

    /** 操作人展示名：优先真实姓名，回退登录账号 */
    private String operatorName() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return "管理员";
        }
        AdminUser admin = adminUserService.getById(userId);
        if (admin == null) {
            return "管理员";
        }
        return admin.getRealName() == null || admin.getRealName().isBlank()
                ? admin.getUsername() : admin.getRealName();
    }
}
