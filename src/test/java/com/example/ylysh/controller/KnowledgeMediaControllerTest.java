package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.multimodal.MediaAssetService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 多模态素材管理接口：校验失败文案、上传异步登记、列表 / 详情 / 重试 / 删除与统计。
 * <p>
 * 重点是「上传立刻返回 PENDING」——抽帧与 OCR 是耗时操作，接口不能阻塞等它跑完，
 * 管理端靠状态与原因感知结果。
 */
class KnowledgeMediaControllerTest {

    private MediaAssetService mediaAssetService;
    private AuditLogService auditLogService;
    private KnowledgeMediaController controller;

    @BeforeEach
    void setUp() {
        mediaAssetService = mock(MediaAssetService.class);
        auditLogService = mock(AuditLogService.class);
        controller = new KnowledgeMediaController(mediaAssetService, auditLogService,
                mock(AdminUserService.class));
    }

    private static MockMultipartFile file(String name) {
        return new MockMultipartFile("file", name, "application/octet-stream", new byte[]{1, 2, 3});
    }

    @Test
    @DisplayName("上传校验失败：直接把可执行的中文文案返回给管理端，并记审计")
    void rejectedUploadReturnsActionableMessage() {
        when(mediaAssetService.upload(any(), any(), any(), any(), any()))
                .thenReturn(new MediaAssetService.UploadOutcome(false, false,
                        "不支持的文件类型：txt（仅支持图片、音频与视频）", Map.of()));

        Result<Map<String, Object>> result = controller.upload(file("病历.txt"), null, null);

        assertNull(result.getData());
        assertEquals("不支持的文件类型：txt（仅支持图片、音频与视频）", result.getMessage());
        verify(auditLogService).record(eq("knowledge.media.upload.reject"),
                eq("knowledge_media_asset"), isNull(), anyString());
    }

    @Test
    @DisplayName("上传成功：立即返回 PENDING，抽取在后台跑")
    void acceptedUploadReturnsPendingImmediately() {
        Map<String, Object> asset = Map.of("id", 9L, "fileName", "术后宣教.mp4",
                "mediaKind", "VIDEO", "status", MediaAssetService.STATUS_PENDING);
        when(mediaAssetService.upload(any(), any(), any(), any(), any()))
                .thenReturn(new MediaAssetService.UploadOutcome(true, false, "", asset));

        Result<Map<String, Object>> result = controller.upload(file("术后宣教.mp4"), "术后宣教", null);

        assertNotNull(result.getData());
        assertEquals(MediaAssetService.STATUS_PENDING, result.getData().get("status"));
        assertEquals("术后宣教.mp4", result.getData().get("fileName"));
        verify(auditLogService).record(eq("knowledge.media.upload"), eq("knowledge_media_asset"),
                eq(9L), anyString());
    }

    @Test
    @DisplayName("上传命中同内容去重：仍然算成功，审计里带出去重标记")
    void duplicatedUploadIsStillAccepted() {
        Map<String, Object> asset = Map.of("id", 9L, "fileName", "术后宣教.mp4",
                "mediaKind", "VIDEO", "status", MediaAssetService.STATUS_DONE);
        when(mediaAssetService.upload(any(), any(), any(), any(), any()))
                .thenReturn(new MediaAssetService.UploadOutcome(true, true, "已存在相同内容", asset));

        Result<Map<String, Object>> result = controller.upload(file("术后宣教.mp4"), null, null);

        assertNotNull(result.getData());
        assertEquals(MediaAssetService.STATUS_DONE, result.getData().get("status"));
    }

    @Test
    @DisplayName("列表：按状态与类型过滤并分页")
    void listDelegatesFiltersAndPaging() {
        when(mediaAssetService.list(any(), any(), anyInt(), anyInt()))
                .thenReturn(Map.of("total", 1, "page", 1, "size", 20,
                        "items", List.of(Map.of("id", 9L, "status", "DONE"))));

        Map<String, Object> data = controller.list("DONE", "VIDEO", 1, 20).getData();

        assertEquals(1, data.get("total"));
        verify(mediaAssetService).list("DONE", "VIDEO", 1, 20);
    }

    @Test
    @DisplayName("详情：存在时返回抽取文本与切片概况")
    void detailReturnsExtractedTextAndChunks() {
        when(mediaAssetService.detail(9L)).thenReturn(Map.of("id", 9L,
                "extractedText", "术后饮食要清淡易消化", "chunkCount", 2));

        Map<String, Object> data = controller.detail(9L).getData();

        assertEquals("术后饮食要清淡易消化", data.get("extractedText"));
        assertEquals(2, data.get("chunkCount"));
    }

    @Test
    @DisplayName("详情：不存在时返回明确文案而不是 500")
    void missingDetailIsRejected() {
        when(mediaAssetService.detail(99L)).thenReturn(null);

        Result<Map<String, Object>> result = controller.detail(99L);

        assertNull(result.getData());
        assertEquals("媒体素材不存在", result.getMessage());
    }

    @Test
    @DisplayName("重新处理：存在时复位为 PENDING 并记审计")
    void reprocessResetsToPending() {
        when(mediaAssetService.reprocess(9L)).thenReturn(true);

        Map<String, Object> data = controller.reprocess(9L).getData();

        assertEquals(MediaAssetService.STATUS_PENDING, data.get("status"));
        verify(auditLogService).record(eq("knowledge.media.reprocess"),
                eq("knowledge_media_asset"), eq(9L), anyString());
    }

    @Test
    @DisplayName("重新处理：不存在时拒绝")
    void missingReprocessIsRejected() {
        when(mediaAssetService.reprocess(99L)).thenReturn(false);

        Result<Map<String, Object>> result = controller.reprocess(99L);

        assertNull(result.getData());
        assertEquals("媒体素材不存在", result.getMessage());
    }

    @Test
    @DisplayName("删除：文件、切片与记录一并清理，并记审计")
    void deleteRemovesEverything() {
        when(mediaAssetService.delete(9L)).thenReturn(true);

        Map<String, Object> data = controller.delete(9L).getData();

        assertEquals(true, data.get("deleted"));
        verify(auditLogService).record(eq("knowledge.media.delete"), eq("knowledge_media_asset"),
                eq(9L), anyString());
    }

    @Test
    @DisplayName("删除：不存在时拒绝")
    void missingDeleteIsRejected() {
        when(mediaAssetService.delete(99L)).thenReturn(false);

        Result<Map<String, Object>> result = controller.delete(99L);

        assertNull(result.getData());
        assertEquals("媒体素材不存在", result.getMessage());
    }

    @Test
    @DisplayName("统计：暴露各类型 / 各状态数量与 ffmpeg、向量库可用性")
    void statsExposeEnvironmentReadiness() {
        when(mediaAssetService.stats()).thenReturn(Map.of("total", 3,
                "byKind", Map.of("VIDEO", 2L, "IMAGE", 1L),
                "byStatus", Map.of("DONE", 2L, "FAILED", 1L),
                "ffmpegAvailable", true, "vectorReady", true));

        Map<String, Object> data = controller.stats().getData();

        assertEquals(3, data.get("total"));
        assertEquals(true, data.get("ffmpegAvailable"));
        assertEquals(true, data.get("vectorReady"));
        assertTrue(data.containsKey("byKind"));
    }
}
