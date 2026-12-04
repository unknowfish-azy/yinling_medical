package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.entity.DrugMaster;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.DrugAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 药品主数据维护（管理端，仅管理员可访问）。
 * <p>
 * 写入的是可运营覆盖层：同名条目覆盖 {@code DrugCatalog} 内置结论，写完立即生效。
 * 所有写操作进审计日志——药品数据会直接影响剂量校验与相互作用提示，改动必须留痕。
 */
@RestController
@RequestMapping("/api/admin/drugs")
@RequiredArgsConstructor
public class AdminDrugController {

    private final DrugAdminService drugAdminService;
    private final AuditLogService auditLogService;

    @GetMapping
    public Result<Map<String, Object>> list(@RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) String category,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        return Result.ok(drugAdminService.list(keyword, category, page, size));
    }

    @PostMapping
    public Result<DrugMaster> create(@RequestBody DrugMaster drug) {
        try {
            DrugMaster saved = drugAdminService.create(drug);
            auditLogService.record("admin.drug.create", "drug", saved.getId(),
                    "新增药品：" + saved.getGenericName() + "（"
                            + saved.getCriticality() + " / " + nullToDash(saved.getCategory()) + "）");
            return Result.ok(saved);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    @PutMapping("/{id}")
    public Result<DrugMaster> update(@PathVariable Long id, @RequestBody DrugMaster drug) {
        try {
            DrugMaster saved = drugAdminService.update(id, drug);
            auditLogService.record("admin.drug.update", "drug", id,
                    "修改药品：" + saved.getGenericName() + "（"
                            + saved.getCriticality() + " / " + nullToDash(saved.getCategory()) + "）");
            return Result.ok(saved);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        try {
            drugAdminService.delete(id);
            auditLogService.record("admin.drug.delete", "drug", id, "删除药品主数据 id=" + id);
            return Result.ok(null);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    private String nullToDash(String text) {
        return text == null || text.isBlank() ? "未分类" : text;
    }
}
