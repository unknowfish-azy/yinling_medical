package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.dto.ApiCredentialTestResult;
import com.example.ylysh.entity.ApiCredential;
import com.example.ylysh.service.ApiCredentialService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 凭证管理端接口测试：结果包装、操作人取自登录态、入参直透服务层。
 */
class CredentialAdminControllerTest {

    private ApiCredentialService service;
    private CredentialAdminController controller;

    @BeforeEach
    void setUp() {
        service = mock(ApiCredentialService.class);
        controller = new CredentialAdminController(service);
    }

    @Test
    @DisplayName("新增：返回成功码与凭证元数据，操作人带 admin: 前缀")
    void createWrapsResult() {
        ApiCredential entity = new ApiCredential();
        entity.setId(7L);
        entity.setName("deepseek");
        entity.setStatus(ApiCredential.STATUS_DISABLED);
        when(service.create(any(ApiCredentialRequest.class), any())).thenReturn(entity);

        Result<ApiCredential> result = controller.create(new ApiCredentialRequest());

        assertThat(result.getCode()).isEqualTo(0);
        assertThat(result.getData().getId()).isEqualTo(7L);
        verify(service).create(any(ApiCredentialRequest.class), eq("admin:null"));
    }

    @Test
    @DisplayName("删除：无数据返回，仅回调服务层")
    void deleteReturnsNoData() {
        Result<Void> result = controller.delete(7L);

        assertThat(result.getCode()).isEqualTo(0);
        assertThat(result.getData()).isNull();
        verify(service).delete(7L, "admin:null");
    }

    @Test
    @DisplayName("连接测试：结果原样包装返回")
    void testWrapsResult() {
        when(service.test(eq(7L), any())).thenReturn(
                new ApiCredentialTestResult(true, 200, 88L, "chat/completions 连通"));

        ApiCredentialTestResult data = controller.test(7L).getData();

        assertThat(data.isSuccess()).isTrue();
        assertThat(data.getHttpStatus()).isEqualTo(200);
        assertThat(data.getCostMs()).isEqualTo(88L);
    }

    @Test
    @DisplayName("列表：按渠道过滤并透传")
    void listPassesChannel() {
        when(service.list("llm")).thenReturn(List.of(new ApiCredential()));

        List<ApiCredential> data = controller.list("llm").getData();

        assertThat(data).hasSize(1);
        verify(service).list("llm");
    }
}
