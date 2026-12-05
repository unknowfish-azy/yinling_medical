package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.service.HuaweiOcrService;
import com.example.ylysh.service.ocr.OcrStructureService;
import com.example.ylysh.service.ocr.OcrStructuredDocument;
import com.example.ylysh.service.ocr.OcrTextBlock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * OcrController 入参校验、成功路径与异常分支。
 * 外部依赖 HuaweiOcrService / OcrStructureService 全部 Mock，不触达真实 OCR 或存储。
 */
@ExtendWith(MockitoExtension.class)
class OcrControllerTest {

    @Mock
    private HuaweiOcrService huaweiOcrService;
    @Mock
    private OcrStructureService ocrStructureService;

    private OcrController controller;

    @BeforeEach
    void setUp() {
        controller = new OcrController(huaweiOcrService, ocrStructureService);
    }

    /**
     * 场景：结构化接口未收到文件
     * 前置：无
     * 输入：file = null
     * 预期：400，提示图片不能为空，不调用任何外部服务
     */
    @Test
    @DisplayName("结构化接口：file 为 null 返回 400")
    void shouldRejectNullFileForStructured() {
        ResponseEntity<Result<OcrStructuredDocument>> response = controller.structured(null);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("图片不能为空", response.getBody().getMessage());
        verifyNoInteractions(huaweiOcrService, ocrStructureService);
    }

    /**
     * 场景：结构化接口收到空文件
     * 前置：上传文件长度为 0
     * 输入：空 byte[]
     * 预期：400，不调用 OCR
     */
    @Test
    @DisplayName("结构化接口：空文件返回 400")
    void shouldRejectEmptyFileForStructured() {
        MockMultipartFile file = new MockMultipartFile("file", "empty.jpg", "image/jpeg", new byte[0]);

        ResponseEntity<Result<OcrStructuredDocument>> response = controller.structured(file);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        verifyNoInteractions(huaweiOcrService, ocrStructureService);
    }

    /**
     * 场景：结构化接口正常执行
     * 前置：通用 OCR 返回两个文字块，结构化服务返回药盒文档
     * 输入：非空图片
     * 预期：200；OCR 只调用一次；结构化服务收到同一份文字块列表
     */
    @Test
    @DisplayName("结构化接口：成功路径只调用一次 OCR 并透传结果")
    void shouldCallOcrOnceAndPassSameBlocks() {
        List<OcrTextBlock> blocks = List.of(
                new OcrTextBlock("药品名称:阿司匹林肠溶片", 0.98, List.of()));
        OcrStructuredDocument document = document();
        MockMultipartFile file = new MockMultipartFile("file", "box.jpg", "image/jpeg", new byte[]{1, 2});
        when(huaweiOcrService.recognizeBlocks(any())).thenReturn(blocks);
        when(ocrStructureService.structure(any())).thenReturn(document);

        ResponseEntity<Result<OcrStructuredDocument>> response = controller.structured(file);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, response.getBody().getCode());
        assertSame(document, response.getBody().getData());
        verify(huaweiOcrService, times(1)).recognizeBlocks(any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<OcrTextBlock>> captor = ArgumentCaptor.forClass(List.class);
        verify(ocrStructureService).structure(captor.capture());
        assertSame(blocks, captor.getValue());
    }

    /**
     * 场景：读取上传文件失败
     * 前置：MultipartFile.getBytes 抛 IOException
     * 输入：模拟文件
     * 预期：500，提示读取图片失败，不进入结构化
     */
    @Test
    @DisplayName("结构化接口：读取文件 IOException 返回 500")
    void shouldReturn500WhenReadingFileFails() throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getBytes()).thenThrow(new IOException("disk"));

        ResponseEntity<Result<OcrStructuredDocument>> response = controller.structured(file);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("读取图片失败", response.getBody().getMessage());
        verify(ocrStructureService, never()).structure(any());
    }

    /**
     * 场景：OCR 引擎不可用
     * 前置：recognizeBlocks 抛运行时异常
     * 输入：合法图片
     * 预期：500，透传引擎错误信息
     */
    @Test
    @DisplayName("结构化接口：OCR 引擎异常返回 500")
    void shouldReturn500WhenOcrEngineFails() {
        MockMultipartFile file = new MockMultipartFile("file", "box.jpg", "image/jpeg", new byte[]{1});
        when(huaweiOcrService.recognizeBlocks(any())).thenThrow(new IllegalStateException("ocr timeout"));

        ResponseEntity<Result<OcrStructuredDocument>> response = controller.structured(file);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("ocr timeout", response.getBody().getMessage());
        verify(ocrStructureService, never()).structure(any());
    }

    /**
     * 场景：结构化解析失败
     * 前置：OCR 成功但 structure 抛异常
     * 输入：合法图片
     * 预期：500，透传解析错误信息
     */
    @Test
    @DisplayName("结构化接口：解析异常返回 500")
    void shouldReturn500WhenStructureFails() {
        MockMultipartFile file = new MockMultipartFile("file", "box.jpg", "image/jpeg", new byte[]{1});
        when(huaweiOcrService.recognizeBlocks(any())).thenReturn(List.of());
        when(ocrStructureService.structure(any())).thenThrow(new IllegalStateException("parse error"));

        ResponseEntity<Result<OcrStructuredDocument>> response = controller.structured(file);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("parse error", response.getBody().getMessage());
    }

    /**
     * 场景：旧版文字接口参数校验
     * 前置：无
     * 输入：file = null / 空文件
     * 预期：均返回 400
     */
    @Test
    @DisplayName("文字接口：null 与空文件均返回 400")
    void shouldRejectInvalidFileForRecognize() {
        assertEquals(HttpStatus.BAD_REQUEST, controller.recognize(null).getStatusCode());
        MockMultipartFile empty = new MockMultipartFile("file", "empty.jpg", "image/jpeg", new byte[0]);
        assertEquals(HttpStatus.BAD_REQUEST, controller.recognize(empty).getStatusCode());
    }

    /**
     * 场景：旧版文字接口正常执行
     * 前置：OCR 返回药名
     * 输入：合法图片
     * 预期：200，data 为药名
     */
    @Test
    @DisplayName("文字接口：成功返回药名")
    void shouldReturnMedicineName() {
        MockMultipartFile file = new MockMultipartFile("file", "box.jpg", "image/jpeg", new byte[]{1});
        when(huaweiOcrService.recognizeText(any())).thenReturn("阿司匹林肠溶片");

        ResponseEntity<Result<String>> response = controller.recognize(file);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("阿司匹林肠溶片", response.getBody().getData());
    }

    /**
     * 场景：旧版文字接口读取文件失败
     * 前置：getBytes 抛 IOException
     * 输入：模拟文件
     * 预期：500，提示读取图片失败
     */
    @Test
    @DisplayName("文字接口：读取文件失败返回 500")
    void shouldReturn500WhenRecognizeReadFails() throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getBytes()).thenThrow(new IOException("disk"));

        ResponseEntity<Result<String>> response = controller.recognize(file);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("读取图片失败", response.getBody().getMessage());
    }

    /**
     * 场景：旧版文字接口 OCR 异常
     * 前置：recognizeText 抛运行时异常
     * 输入：合法图片
     * 预期：500，透传错误信息
     */
    @Test
    @DisplayName("文字接口：OCR 异常返回 500")
    void shouldReturn500WhenRecognizeOcrFails() {
        MockMultipartFile file = new MockMultipartFile("file", "box.jpg", "image/jpeg", new byte[]{1});
        when(huaweiOcrService.recognizeText(any())).thenThrow(new IllegalStateException("engine down"));

        ResponseEntity<Result<String>> response = controller.recognize(file);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("engine down", response.getBody().getMessage());
        assertTrue(response.getBody().getCode() != 0);
    }

    private OcrStructuredDocument document() {
        return new OcrStructuredDocument("1.0", "DRUG_BOX", 0.9, 100, 100,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }
}