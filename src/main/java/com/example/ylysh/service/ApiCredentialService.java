package com.example.ylysh.service;

import com.example.ylysh.dto.ApiCredentialRequest;
import com.example.ylysh.dto.ApiCredentialTestResult;
import com.example.ylysh.entity.ApiCredential;

import java.util.List;

/**
 * 第三方 API 凭证管理：密文存储、生命周期、连接测试与中转解析。
 * <p>
 * 密钥只在 {@link #resolve} 返回的内存对象中出现，供中转服务注入请求头，
 * 任何对外接口都不会回传明文或密文。
 */
public interface ApiCredentialService {

    /** 新增凭证，初始为禁用状态，测试通过后再启用 */
    ApiCredential create(ApiCredentialRequest request, String operator);

    /** 更新凭证；request.secret 非空时轮换密钥并递增版本 */
    ApiCredential update(Long id, ApiCredentialRequest request, String operator);

    /** 启用 / 禁用 */
    ApiCredential changeStatus(Long id, String status, String operator);

    /** 删除：清空两段密文并置为 DELETED，保留审计 */
    void delete(Long id, String operator);

    /** 列表（不含密文），可按渠道过滤 */
    List<ApiCredential> list(String channel);

    /** 单个凭证元数据 */
    ApiCredential getMeta(Long id);

    /** 连接测试：用真实密钥探测第三方接口，结果写审计 */
    ApiCredentialTestResult test(Long id, String operator);

    /**
     * 中转解析并校验调用方：凭证配置了 allowed_callers 时，调用方必须命中白名单。
     * 白名单为空表示不限制调用方（仅内部令牌鉴权）。
     */
    ResolvedCredential resolve(Long id, String caller);

    /**
     * 记录一次中转调用并溯源：操作人记为 {@code relay:<caller>}，审计含来源 IP 与目标路径。
     */
    void recordRelay(Long id, String caller, String path, String sourceIp);

    /**
     * 登记一次健康探测结果。
     *
     * @return 连续失败次数（成功返回 0）
     */
    int registerProbeResult(Long id, boolean success);

    /** 是否存在任何凭证（含已删除）：用于判断种子凭证是否已迁入 */
    boolean existsAny();

    /**
     * 中转解析结果：仅在管理层内部使用，禁止序列化返回给任务层。
     */
    record ResolvedCredential(Long id, String endpoint, String model, String secret) {
    }
}
