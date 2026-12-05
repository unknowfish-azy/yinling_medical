package com.example.ylysh.service;

import com.example.ylysh.service.ocr.OcrTextBlock;
import com.huaweicloud.sdk.ocr.v1.OcrClient;
import com.huaweicloud.sdk.ocr.v1.model.GeneralTextResult;
import com.huaweicloud.sdk.ocr.v1.model.GeneralTextWordsBlockList;
import com.huaweicloud.sdk.ocr.v1.model.RecognizeGeneralTextResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 华为 OCR 适配层：参数校验、响应映射与引擎异常传递。
 * OcrClient 使用 Mock，测试不发起任何网络请求。
 */
class HuaweiOcrServiceTest {

    /**
     * 场景：图片为空
     * 前置：服务已配置凭证
     * 输入：空 byte[]
     * 预期：IllegalArgumentException，提示图片内容不能为空
     */
    @Test
    @DisplayName("参数校验：空图片抛出 IllegalArgumentException")
    void shouldRejectEmptyImage() {
        HuaweiOcrService service = new HuaweiOcrService("ak", "sk", "project", "cn-north-4");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.recognizeBlocks(new byte[0]));
        assertEquals("图片内容不能为空", error.getMessage());
    }

    /**
     * 场景：未配置 AK/SK
     * 前置：ak、sk 为空
     * 输入：非空图片
     * 预期：IllegalStateException，提示缺少 AK/SK
     */
    @Test
    @DisplayName("参数校验：缺少 AK/SK 抛出 IllegalStateException")
    void shouldRejectMissingCredentials() {
        HuaweiOcrService service = new HuaweiOcrService("", "", "project", "cn-north-4");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.recognizeBlocks(new byte[]{1}));
        assertTrue(error.getMessage().contains("huawei.cloud.ak"));
    }

    /**
     * 场景：未配置项目 ID
     * 前置：AK/SK 已配置，project-id 为空
     * 输入：非空图片
     * 预期：IllegalStateException，提示缺少 project-id
     */
    @Test
    @DisplayName("参数校验：缺少 project-id 抛出 IllegalStateException")
    void shouldRejectMissingProjectId() {
        HuaweiOcrService service = new HuaweiOcrService("ak", "sk", " ", "cn-north-4");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.recognizeBlocks(new byte[]{1}));
        assertTrue(error.getMessage().contains("project-id"));
    }

    /**
     * 场景：OCR 服务返回非 200
     * 前置：Mock 客户端返回 HTTP 500
     * 输入：非空图片
     * 预期：IllegalStateException，提示 HTTP 500
     */
    @Test
    @DisplayName("引擎不可用：HTTP 500 抛出异常")
    void shouldRejectNon200Response() {
        HuaweiOcrService service = serviceWithClient(response(500, null));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.recognizeBlocks(new byte[]{1}));
        assertTrue(error.getMessage().contains("HTTP 500"));
    }

    /**
     * 场景：OCR 返回 200 但没有 result
     * 前置：Mock 客户端返回空结果
     * 输入：非空图片
     * 预期：IllegalStateException
     */
    @Test
    @DisplayName("引擎空响应：200 且 result 为空抛出异常")
    void shouldRejectNullResult() {
        HuaweiOcrService service = serviceWithClient(response(200, null));

        assertThrows(IllegalStateException.class, () -> service.recognizeBlocks(new byte[]{1}));
    }

    /**
     * 场景：OCR 返回空文字块
     * 前置：result 存在但 wordsBlockList 为 null
     * 输入：非空图片
     * 预期：返回空列表，不抛异常
     */
    @Test
    @DisplayName("空结果：wordsBlockList 为 null 返回空列表")
    void shouldReturnEmptyWhenNoBlocks() {
        HuaweiOcrService service = serviceWithClient(response(200, new GeneralTextResult()));

        assertTrue(service.recognizeBlocks(new byte[]{1}).isEmpty());
    }

    /**
     * 场景：正常映射坐标与置信度
     * 前置：两个文字块，一个坐标完整，一个坐标与置信度为空
     * 输入：非空图片
     * 预期：完整块保留 4 个坐标点与 0.98 置信度；空块置信度默认 0.9、polygon 为空
     */
    @Test
    @DisplayName("结果映射：坐标与置信度标准化")
    void shouldMapLocationAndConfidence() {
        GeneralTextWordsBlockList withGeometry = new GeneralTextWordsBlockList()
                .withWords("阿司匹林肠溶片")
                .withConfidence(0.98f)
                .withLocation(List.of(
                        List.of(10, 20), List.of(110, 20), List.of(110, 40), List.of(10, 40)));
        GeneralTextWordsBlockList withoutGeometry = new GeneralTextWordsBlockList()
                .withWords("国药准字H12345678");
        GeneralTextResult result = new GeneralTextResult()
                .withWordsBlockList(List.of(withGeometry, withoutGeometry));

        List<OcrTextBlock> blocks = serviceWithClient(response(200, result))
                .recognizeBlocks(new byte[]{1});

        assertEquals(2, blocks.size());
        assertEquals(4, blocks.get(0).polygon().size());
        assertEquals(0.98, blocks.get(0).confidence(), 0.001);
        assertEquals(10, blocks.get(0).minX());
        assertEquals(0.9, blocks.get(1).confidence(), 0.001);
        assertTrue(blocks.get(1).polygon().isEmpty());
    }

    /**
     * 场景：坐标点格式异常
     * 前置：location 含 null 与不足两个元素的点
     * 输入：非空图片
     * 预期：只保留合法坐标点，不抛异常
     */
    @Test
    @DisplayName("结果映射：非法坐标点被安全跳过")
    void shouldSkipInvalidLocationPoints() {
        GeneralTextWordsBlockList block = new GeneralTextWordsBlockList()
                .withWords("文本")
                .withConfidence(0.9f)
                .withLocation(Arrays.asList(null, List.of(1), List.of(2, 3)));
        GeneralTextResult result = new GeneralTextResult().withWordsBlockList(List.of(block));

        List<OcrTextBlock> blocks = serviceWithClient(response(200, result))
                .recognizeBlocks(new byte[]{1});

        assertEquals(1, blocks.get(0).polygon().size());
        assertEquals(2, blocks.get(0).polygon().get(0).x());
        assertEquals(3, blocks.get(0).polygon().get(0).y());
    }

    /**
     * 场景：引擎调用超时/不可用
     * 前置：Mock 客户端直接抛 RuntimeException
     * 输入：非空图片
     * 预期：异常向上传递；当前适配层没有备用引擎，因此不产生降级结果
     */
    @Test
    @DisplayName("引擎超时：异常向上传递且无备用引擎降级")
    void shouldPropagateEngineException() {
        OcrClient client = mock(OcrClient.class);
        when(client.recognizeGeneralText(any())).thenThrow(new RuntimeException("timeout"));
        HuaweiOcrService service = new HuaweiOcrService("ak", "sk", "project", "cn-north-4");
        ReflectionTestUtils.setField(service, "ocrClient", client);

        RuntimeException error = assertThrows(RuntimeException.class,
                () -> service.recognizeBlocks(new byte[]{1}));
        assertEquals("timeout", error.getMessage());
    }

    /**
     * 场景：旧版药名识别成功
     * 前置：文字块包含噪声行与含剂型的药名
     * 输入：非空图片
     * 预期：返回药名，不返回批准文号
     */
    @Test
    @DisplayName("药名识别：跳过噪声行并返回药名")
    void shouldExtractMedicineName() {
        HuaweiOcrService service = serviceWithBlocks(List.of(
                block("国药准字H12345678"),
                block("阿司匹林肠溶片")));

        assertEquals("阿司匹林肠溶片", service.recognizeText(new byte[]{1}));
    }

    /**
     * 场景：旧版药名识别失败
     * 前置：文字块只有噪声行
     * 输入：非空图片
     * 预期：IllegalStateException，提示未识别到药品名称
     */
    /**
     * 场景：旧版药名识别遇到空文字块
     * 前置：wordsBlockList 为空
     * 输入：非空图片
     * 预期：IllegalStateException，提示未识别到药品名称
     */
    @Test
    @DisplayName("药名识别：空文字块抛出异常")
    void shouldThrowWhenBlocksEmpty() {
        HuaweiOcrService service = serviceWithBlocks(List.of());

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.recognizeText(new byte[]{1}));
        assertEquals("未识别到药品名称", error.getMessage());
    }

    @Test
    @DisplayName("药名识别：无有效药名抛出异常")
    void shouldThrowWhenNoMedicineName() {
        HuaweiOcrService service = serviceWithBlocks(List.of(block("国药准字H12345678")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.recognizeText(new byte[]{1}));
        assertEquals("未识别到药品名称", error.getMessage());
    }

    /**
     * 场景：原文拼接
     * 前置：文字块包含 null 与空白 words
     * 输入：非空图片
     * 预期：只拼接有效文字，以空格分隔
     */
    @Test
    @DisplayName("原文拼接：过滤空文字块")
    void shouldJoinRawText() {
        HuaweiOcrService service = serviceWithBlocks(List.of(
                block("第一行"), new GeneralTextWordsBlockList(), block("第二行")));

        assertEquals("第一行 第二行", service.recognizeRawText(new byte[]{1}));
    }

    /**
     * 场景：原文拼接无文字块
     * 前置：wordsBlockList 为空
     * 输入：非空图片
     * 预期：返回空串
     */
    @Test
    @DisplayName("原文拼接：无文字块返回空串")
    void shouldReturnEmptyRawText() {
        HuaweiOcrService service = serviceWithBlocks(List.of());

        assertEquals("", service.recognizeRawText(new byte[]{1}));
    }

    /**
     * 场景：文字行清洗
     * 前置：文字块含中文空格与重复行
     * 输入：非空图片
     * 预期：去空格并去重
     */
    @Test
    @DisplayName("文字行：清洗中文空格并去重")
    void shouldCleanAndDistinctLines() {
        HuaweiOcrService service = serviceWithBlocks(List.of(
                block("第一 行"), block("第一 行"), block("第二行")));

        assertEquals(List.of("第一行", "第二行"), service.recognizeLines(new byte[]{1}));
    }

    /**
     * 场景：文字行无文字块
     * 前置：wordsBlockList 为空
     * 输入：非空图片
     * 预期：返回空列表
     */
    @Test
    @DisplayName("文字行：无文字块返回空列表")
    void shouldReturnEmptyLines() {
        HuaweiOcrService service = serviceWithBlocks(List.of());

        assertTrue(service.recognizeLines(new byte[]{1}).isEmpty());
    }

    private HuaweiOcrService serviceWithBlocks(List<GeneralTextWordsBlockList> blocks) {
        GeneralTextResult result = new GeneralTextResult().withWordsBlockList(blocks);
        return serviceWithClient(response(200, result));
    }

    private GeneralTextWordsBlockList block(String words) {
        return new GeneralTextWordsBlockList().withWords(words).withConfidence(0.95f);
    }

    private HuaweiOcrService serviceWithClient(RecognizeGeneralTextResponse response) {
        OcrClient client = mock(OcrClient.class);
        when(client.recognizeGeneralText(any())).thenReturn(response);
        HuaweiOcrService service = new HuaweiOcrService("ak", "sk", "project", "cn-north-4");
        ReflectionTestUtils.setField(service, "ocrClient", client);
        return service;
    }

    private RecognizeGeneralTextResponse response(int status, GeneralTextResult result) {
        RecognizeGeneralTextResponse response = mock(RecognizeGeneralTextResponse.class);
        when(response.getHttpStatusCode()).thenReturn(status);
        when(response.getResult()).thenReturn(result);
        return response;
    }
}