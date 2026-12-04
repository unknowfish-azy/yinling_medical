package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.service.HuaweiOcrService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * 药盒图片识别接口，供家属端「拍照识别 / 本地上传」调用。
 * <p>
 * 路径必须在 {@code /api/**} 之下：鉴权拦截器只拦这一段，挂在根路径的 {@code /ocr}
 * 等于把付费的云 OCR 变成匿名可刷的公开代理。
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class OcrController {

    private final HuaweiOcrService huaweiOcrService;

    /**
     * 上传药盒图片，返回识别出的文字。
     *
     * @param file 图片文件（FormData 字段名 file）
     */
    @PostMapping("/ocr")
    public ResponseEntity<Result<String>> recognize(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Result.fail("图片不能为空"));
        }
        try {
            String text = huaweiOcrService.recognizeText(file.getBytes());
            return ResponseEntity.ok(Result.ok(text));
        } catch (IOException e) {
            log.error("读取上传图片失败", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Result.fail("读取图片失败"));
        } catch (Exception e) {
            log.error("药盒图片识别失败", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Result.fail(e.getMessage()));
        }
    }
}
