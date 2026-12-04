package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.ElderClinical;
import com.example.ylysh.service.DoseCheckService;
import com.example.ylysh.service.DrugKnowledgeService;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 临床档案与药品主数据接口。
 * <p>
 * 档案只收剂量判断真正用到的字段（体重、eGFR、肝功能、过敏史、诊断），
 * 按最小必要原则存，不在这里堆完整病历。
 * 剂量校验结果一律带「不替代医嘱」声明，前端不允许把它渲染成处方建议。
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ClinicalController {

    private final DoseCheckService doseCheckService;
    private final DrugKnowledgeService drugKnowledgeService;
    private final FamilyElderService familyElderService;

    /** 读取老人临床档案；未录入时返回 recorded=false，而不是 404 */
    @GetMapping("/elder-clinical/{elderId}")
    public Result<Map<String, Object>> clinical(@PathVariable Long elderId) {
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("只能查看已绑定老人的临床档案");
        }
        ElderClinical clinical = doseCheckService.clinicalOf(elderId);
        if (clinical == null) {
            return Result.ok(Map.of("elderId", elderId, "recorded", false,
                    "hint", "尚未录入体重、eGFR、肝功能与过敏史，剂量校验只能给出通用提示"));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("recorded", true);
        data.put("weightKg", clinical.getWeightKg());
        data.put("heightCm", clinical.getHeightCm());
        data.put("egfr", clinical.getEgfr());
        data.put("alt", clinical.getAlt());
        data.put("childPugh", clinical.getChildPugh());
        data.put("allergies", clinical.getAllergies());
        data.put("diagnoses", clinical.getDiagnoses());
        data.put("updatedAt", clinical.getUpdatedAt());
        return Result.ok(data);
    }

    /** 保存临床档案（upsert），记录修改人 */
    @PutMapping("/elder-clinical/{elderId}")
    public Result<Map<String, Object>> saveClinical(@PathVariable Long elderId,
                                                    @RequestBody ElderClinical clinical) {
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("只能维护已绑定老人的临床档案");
        }
        if (!familyElderService.canWrite(UserContext.getUserId(), elderId)) {
            return Result.fail("只读成员不能修改临床档案");
        }
        if (clinical.getEgfr() != null
                && (clinical.getEgfr().doubleValue() < 0 || clinical.getEgfr().doubleValue() > 200)) {
            return Result.fail("eGFR 应在 0~200 之间，请核对后重新提交");
        }
        boolean created = doseCheckService.saveClinical(elderId, clinical, UserContext.getUserId());
        return Result.ok(Map.of("elderId", elderId, "created", created,
                "updatedAt", LocalDateTime.now().toString()));
    }

    /** 药品主数据检索：通用名、别名、类别、ATC 均可匹配 */
    @GetMapping("/drug/search")
    public Result<List<Map<String, Object>>> searchDrugs(@RequestParam(required = false) String keyword,
                                                         @RequestParam(defaultValue = "20") int limit) {
        return Result.ok(drugKnowledgeService.search(keyword, limit));
    }

    /**
     * 剂量校验：不落库，只返回结论与依据，供家属端「这药这么吃行不行」即时查询。
     */
    @PostMapping("/dose-check")
    public Result<Map<String, Object>> doseCheck(@RequestParam Long elderId,
                                                 @RequestParam String drug,
                                                 @RequestParam(required = false) String dosage,
                                                 @RequestParam(required = false) Integer times) {
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("只能校验已绑定老人的用药");
        }
        return Result.ok(doseCheckService.check(elderId, drug, dosage, times));
    }
}
