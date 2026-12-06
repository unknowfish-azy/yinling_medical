package com.example.ylysh.service.ocr;

import com.example.ylysh.entity.OcrFieldConfirmation;
import com.example.ylysh.entity.OcrRecognition;

import java.util.List;

/** 识别任务及其字段确认明细。 */
public record OcrRecognitionView(
        OcrRecognition recognition,
        List<OcrFieldConfirmation> fields) {

    public OcrRecognitionView {
        fields = fields == null ? List.of() : List.copyOf(fields);
    }
}