package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.service.ocr.DrugStandardizationResult;
import com.example.ylysh.service.ocr.DrugStandardizationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 药品名称标准化接口：供识别确认页把人工修正后的药名映射到药品实体。
 * <p>
 * 只做映射与来源回显，不创建用药计划，也不写入药品主数据。
 */
@RestController
@RequestMapping("/api/medications")
@RequiredArgsConstructor
public class MedicationStandardizationController {

    private final DrugStandardizationService standardizationService;

    @PostMapping("/normalize")
    public Result<DrugStandardizationResult> normalize(@RequestBody Map<String, String> body) {
        String name = body == null ? null : body.get("name");
        if (name == null || name.isBlank()) {
            return Result.fail("药品名称不能为空");
        }
        return Result.ok(standardizationService.standardize(name));
    }
}