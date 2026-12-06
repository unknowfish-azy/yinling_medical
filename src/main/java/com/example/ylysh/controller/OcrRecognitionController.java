package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.OcrRecognition;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.HuaweiOcrService;
import com.example.ylysh.service.ocr.OcrFieldDecision;
import com.example.ylysh.service.ocr.OcrRecognitionService;
import com.example.ylysh.service.ocr.OcrRecognitionView;
import com.example.ylysh.service.ocr.OcrStructureService;
import com.example.ylysh.service.ocr.OcrStructuredDocument;
import com.example.ylysh.service.ocr.OcrTextBlock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * 药品识别任务与字段确认接口。
 * <p>
 * 与 {@link OcrController} 的分工：{@code /api/ocr} 只返回一次性识别文本，
 * 本控制器把识别结果落库并支持逐字段人工确认，供"拍照即建档"主链路使用。
 * 所有接口都校验老人访问权限，不能靠前端隐藏按钮代替后端鉴权。
 */
@Slf4j
@RestController
@RequestMapping("/api/ocr")
@RequiredArgsConstructor
public class OcrRecognitionController {

    private final HuaweiOcrService huaweiOcrService;
    private final OcrStructureService ocrStructureService;
    private final OcrRecognitionService recognitionService;
    private final FamilyElderService familyElderService;

    /** 上传药盒图片，落库识别任务与字段确认明细 */
    @PostMapping("/recognize")
    public ResponseEntity<Result<OcrRecognitionView>> recognize(
            @RequestParam("file") MultipartFile file,
            @RequestParam("elderId") Long elderId) {
        if (elderId == null) {
            return ResponseEntity.badRequest().body(Result.fail("缺少老人ID"));
        }
        if (!canAccess(elderId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Result.fail("只能为自己或已绑定老人识别药品"));
        }
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Result.fail("图片不能为空"));
        }
        try {
            List<OcrTextBlock> blocks = huaweiOcrService.recognizeBlocks(file.getBytes());
            OcrStructuredDocument document = ocrStructureService.structure(blocks);
            OcrRecognitionView view = recognitionService.recognize(
                    elderId, document, UserContext.getUserId(), UserContext.getRole());
            return ResponseEntity.ok(Result.ok(view));
        } catch (IOException e) {
            log.error("读取上传图片失败", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Result.fail("读取图片失败"));
        } catch (RuntimeException e) {
            log.error("OCR 识别任务落库失败", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Result.fail("识别服务暂时不可用，请稍后重试"));
        }
    }

    /** 识别任务详情：字段原值、置信度、确认状态与标准化结果 */
    @GetMapping("/recognitions/{recognitionId}")
    public Result<OcrRecognitionView> detail(@PathVariable String recognitionId) {
        try {
            OcrRecognitionView view = recognitionService.get(recognitionId);
            if (!canAccess(view.recognition().getElderId())) {
                return Result.fail("只能查看已绑定老人的识别结果");
            }
            return Result.ok(view);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 待人工确认队列 */
    @GetMapping("/recognitions/pending")
    public Result<List<OcrRecognition>> pending(@RequestParam Long elderId) {
        if (!canAccess(elderId)) {
            return Result.fail("只能查看已绑定老人的识别队列");
        }
        return Result.ok(recognitionService.pending(elderId));
    }

    /** 逐字段确认：修正值留痕，已确认字段不可就地覆盖 */
    @PostMapping("/recognitions/{recognitionId}/confirm")
    public Result<OcrRecognitionView> confirm(@PathVariable String recognitionId,
                                              @RequestBody List<OcrFieldDecision> decisions) {
        try {
            OcrRecognitionView current = recognitionService.get(recognitionId);
            if (!canAccess(current.recognition().getElderId())) {
                return Result.fail("只能确认已绑定老人的识别结果");
            }
            return Result.ok(recognitionService.confirm(
                    recognitionId, decisions, UserContext.getUserId(), UserContext.getRole()));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 老人本人或已绑定家属可访问；管理员不走业务端接口 */
    private boolean canAccess(Long elderId) {
        Long userId = UserContext.getUserId();
        if (userId == null || elderId == null) {
            return false;
        }
        if (UserContext.isElder()) {
            return userId.equals(elderId);
        }
        return familyElderService.elderIdsOf(userId).contains(elderId);
    }
}