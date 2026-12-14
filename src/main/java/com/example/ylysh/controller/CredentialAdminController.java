package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.dto.ApiCredentialTestResult;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.service.ApiCredentialService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 凭证管理端接口：仅管理员可访问（由 AuthInterceptor 的 /api/admin/ 分支保证）。
 * <p>
 * 支持添加、配置、启停、删除、连接测试与列表查询；响应永不包含密钥明文或密文。
 */
@RestController
@RequestMapping("/api/admin/credentials")
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "security.key-vault", name = "enabled", havingValue = "true")
public class CredentialAdminController {

    private final ApiCredentialService service;

    @PostMapping("/create")
    public Result<ApiCredential> create(@RequestBody ApiCredentialRequest request) {
        return Result.ok(service.create(request, currentOperator()));
    }

    @PutMapping("/{id}")
    public Result<ApiCredential> update(@PathVariable Long id, @RequestBody ApiCredentialRequest request) {
        return Result.ok(service.update(id, request, currentOperator()));
    }

    @PostMapping("/{id}/status")
    public Result<ApiCredential> changeStatus(@PathVariable Long id, @RequestBody StatusRequest request) {
        return Result.ok(service.changeStatus(id, request.getStatus(), currentOperator()));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        service.delete(id, currentOperator());
        return Result.ok();
    }

    @PostMapping("/{id}/test")
    public Result<ApiCredentialTestResult> test(@PathVariable Long id) {
        return Result.ok(service.test(id, currentOperator()));
    }

    @GetMapping("/list")
    public Result<List<ApiCredential>> list(@RequestParam(required = false) String channel) {
        return Result.ok(service.list(channel));
    }

    @GetMapping("/{id}")
    public Result<ApiCredential> detail(@PathVariable Long id) {
        return Result.ok(service.getMeta(id));
    }

    /** 操作人：取自登录态，不接受客户端传入 */
    private String currentOperator() {
        return "admin:" + UserContext.getUserId();
    }

    @lombok.Data
    public static class StatusRequest {
        /** ACTIVE / DISABLED */
        private String status;
    }
}
