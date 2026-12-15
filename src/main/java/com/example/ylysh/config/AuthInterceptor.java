package com.example.ylysh.config;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.security.token.TokenErrorCode;
import com.example.ylysh.security.token.TokenProperties;
import com.example.ylysh.security.token.TokenVerificationException;
import com.example.ylysh.security.token.TokenVerificationResult;
import com.example.ylysh.security.token.TokenVerifier;
import com.example.ylysh.security.vault.KeyVaultProperties;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.TokenBlacklistService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 校验请求头 Authorization: Bearer &lt;token&gt;，并按角色隔离家属端与老人端接口。
 */
@Component
@RequiredArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    private static final String BEARER_PREFIX = "Bearer ";

    /** SOS 触发接口：设备端 / 老人端可直接调用，无需登录 */
    private static final String SOS_API = "/api/emergency/sos";
    /** IoT 设备上报接口：真实设备无用户令牌，按设备序列号识别身份 */
    private static final String IOT_REPORT_API = "/api/iot/report";
    /** 验收通知接口：服务间调用或社区/管理员登录态，禁止匿名访问 */
    private static final String ACCEPTANCE_API_PREFIX = "/acapi/acceptance-notify";
    /** 密钥中转接口：服务间调用，内部令牌鉴权 */
    private static final String KEY_RELAY_PREFIX = "/keyrelay/";

    private final JwtUtil jwtUtil;
    private final CommunityUserService communityUserService;
    private final AdminUserService adminUserService;
    private final TokenBlacklistService tokenBlacklistService;
    private final TokenVerifier tokenVerifier;
    private final TokenProperties tokenProperties;
    /** 密钥中台配置：中转内部令牌唯一来源，避免 @Value 与 Properties 两处配置漂移 */
    private final KeyVaultProperties keyVaultProperties;

    /** 验收通知服务间调用令牌；留空表示只接受社区/管理员登录态 */
    @Value("${app.acceptance.service-token:${ACCEPTANCE_SERVICE_TOKEN:}}")
    private String acceptanceServiceToken;

    /** 平台直连 MCP 的 API Key：配置后可用请求头免登录换取固定家属身份 */
    @Value("${agentarts.mcp.api-key:}")
    private String mcpApiKey;

    /** MCP 通道绑定的家属账号；0 表示未启用，密钥正确也拒绝 */
    @Value("${agentarts.runtime.user-id:0}")
    private long mcpRuntimeUserId;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        // 平台直连 MCP（AgentArts 等）：平台没有家属登录态，用独立 API Key 换取固定身份。
        // 未携带密钥时回落到 JWT，避免把匿名请求直接放进来。
        if (request.getRequestURI().startsWith("/api/agent/mcp")) {
            String providedKey = request.getHeader("X-Mcp-Api-Key");
            if (providedKey != null && !providedKey.isBlank()) {
                if (mcpApiKey == null || mcpApiKey.isBlank() || !mcpApiKey.equals(providedKey)) {
                    return reject(response, 401, "MCP 平台密钥无效");
                }
                if (mcpRuntimeUserId <= 0) {
                    return reject(response, 401, "MCP 平台通道未绑定演示账号");
                }
                UserContext.setUserId(mcpRuntimeUserId);
                UserContext.setRole(UserContext.ROLE_FAMILY);
                return true;
            }
        }

        // 验收通知接口独立鉴权：服务间令牌或社区/管理员登录态，绝不匿名放行
        if (request.getRequestURI().startsWith(ACCEPTANCE_API_PREFIX)) {
            return handleAcceptance(request, response);
        }

        // 密钥中转接口：仅服务端任务层持内部令牌调用，用户令牌与匿名一律拒绝
        if (request.getRequestURI().startsWith(KEY_RELAY_PREFIX)) {
            return handleKeyRelay(request, response);
        }

        // SOS 触发接口：设备端/老人端可匿名呼救，也允许携带令牌以便按归属校验。
        // 令牌无效时不拒绝（真实求助可能来自无登录态的老化设备），按匿名设备签名通道处理。
        if ("POST".equalsIgnoreCase(request.getMethod()) && SOS_API.equals(request.getRequestURI())) {
            applyOptionalSosUser(request);
            return true;
        }
        // IoT 设备上报放行：设备侧只携带 deviceSn，由业务层校验设备合法性
        if ("POST".equalsIgnoreCase(request.getMethod()) && IOT_REPORT_API.equals(request.getRequestURI())) {
            return true;
        }

        if (!authenticate(request, response)) {
            return false;
        }
        String role = UserContext.getRole();

        boolean adminApi = request.getRequestURI().startsWith("/api/admin/");
        boolean getRequest = "GET".equalsIgnoreCase(request.getMethod());
        // 平台能力只读接口：模型、华为云、IoT 设备台账与事件
        boolean platformReadApi = getRequest
                && (request.getRequestURI().startsWith("/api/model/")
                || request.getRequestURI().startsWith("/api/cloud/")
                || request.getRequestURI().startsWith("/api/iot/"));
        // 云能力真实调用测试与设备密钥下发属于平台运维动作
        boolean cloudProbeApi = "POST".equalsIgnoreCase(request.getMethod())
                && "/api/cloud/probe".equals(request.getRequestURI());
        boolean iotSecretApi = "POST".equalsIgnoreCase(request.getMethod())
                && request.getRequestURI().startsWith("/api/iot/devices/")
                && request.getRequestURI().endsWith("/secret");
        // 智能体治理视图：评测报告与差评样本属于平台观测，管理员只读可见；
        // 家属调用同一路径时由控制器按账号范围过滤，拿不到别人家的问答原文
        boolean agentOpsReadApi = getRequest
                && ("/api/agent/evaluation".equals(request.getRequestURI())
                || "/api/agent/feedback/bad-cases".equals(request.getRequestURI()));
        // 管理员负责账号治理、审计与平台能力只读观测，不允许访问业务端接口
        if (UserContext.ROLE_ADMIN.equals(role)) {
            if (!adminApi && !platformReadApi && !cloudProbeApi && !iotSecretApi && !agentOpsReadApi) {
                return rejectForbidden(response, "该接口仅业务端可访问，请切换对应端登录");
            }
            AdminUser admin = adminUserService.getById(UserContext.getUserId());
            if (admin == null || Integer.valueOf(0).equals(admin.getStatus())) {
                return rejectAccountDisabled(response, "该管理员账号已停用，请重新登录");
            }
            return true;
        }
        if (adminApi) {
            return rejectForbidden(response, "请使用管理员账号登录管理后台");
        }

        boolean communityApi = request.getRequestURI().startsWith("/api/community/");
        // 模型中心允许社区端只读访问；训练与版本切换仅社区管理员可执行
        boolean modelApi = request.getRequestURI().startsWith("/api/model/");
        // 社区端与家属端/老人端接口完全隔离，避免跨端越权
        if (UserContext.ROLE_COMMUNITY.equals(role)) {
            if (!communityApi && !modelApi) {
                return rejectForbidden(response, "该接口仅家属端/老人端可访问，请切换对应端登录");
            }
            // 停用后已签发的旧令牌也立即失效
            CommunityUser staff = communityUserService.getById(UserContext.getUserId());
            if (staff == null || Integer.valueOf(0).equals(staff.getStatus())) {
                return rejectAccountDisabled(response, "该社区账号已停用，请联系管理员");
            }
            if (modelApi && !"GET".equalsIgnoreCase(request.getMethod())
                    && !"admin".equals(staff.getRole())) {
                return rejectForbidden(response, "模型训练与版本切换仅社区管理员可操作");
            }
            return true;
        }
        if (communityApi) {
            return rejectForbidden(response, "该接口仅社区工作台可访问，请使用社区账号登录");
        }

        boolean elderApi = isElderApi(request.getRequestURI());
        if (UserContext.ROLE_ELDER.equals(role) && !elderApi) {
            return rejectForbidden(response, "该接口仅家属端可访问，请登录家属端");
        }
        if (UserContext.ROLE_FAMILY.equals(role) && elderApi) {
            return rejectForbidden(response, "该接口仅老人端可访问，请登录老人端");
        }
        return true;
    }

    /**
     * 身份鉴权入口：按 {@code app.token.mode} 选择实现。
     * <p>
     * v1（默认）沿用改造前逻辑，错误文案与 HTTP 状态完全不变；
     * v2 走统一 {@link TokenVerifier}，失败响应体统一为 {@code {code, message, requestId}}。
     */
    private boolean authenticate(HttpServletRequest request, HttpServletResponse response) throws Exception {
        if (isTokenV2()) {
            return authenticateV2(request, response);
        }
        return authenticateV1(request, response);
    }

    /** 改造前鉴权：解析 JWT → 查黑名单 → 读 role（缺省家属）→ 写入上下文 */
    private boolean authenticateV1(HttpServletRequest request, HttpServletResponse response) throws Exception {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return reject(response, 401, "未登录，请先登录");
        }
        Claims claims;
        try {
            claims = jwtUtil.parse(header.substring(BEARER_PREFIX.length()).trim());
        } catch (Exception e) {
            return reject(response, 401, "登录状态已过期，请重新登录");
        }
        if (tokenBlacklistService.isRevoked(claims.getId())) {
            return reject(response, 401, "登录状态已失效，请重新登录");
        }
        String role = claims.get("role", String.class);
        // 兼容改造前签发的家属端令牌（无 role 声明）
        if (role == null) {
            role = UserContext.ROLE_FAMILY;
        }
        if (!UserContext.ROLE_FAMILY.equals(role) && !UserContext.ROLE_ELDER.equals(role)
                && !UserContext.ROLE_COMMUNITY.equals(role) && !UserContext.ROLE_ADMIN.equals(role)) {
            return reject(response, 401, "登录状态无效，请重新登录");
        }
        UserContext.setUserId(Long.valueOf(claims.getSubject()));
        UserContext.setRole(role);
        return true;
    }

    /** 统一校验器鉴权：存在性 → 结构 → kid → 签名 → 时间 → 吊销 → 版本 → 声明自洽 */
    private boolean authenticateV2(HttpServletRequest request, HttpServletResponse response) throws Exception {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return rejectToken(response, TokenErrorCode.TOKEN_MISSING, null);
        }
        TokenVerificationResult result;
        try {
            result = tokenVerifier.verify(header.substring(BEARER_PREFIX.length()).trim());
        } catch (TokenVerificationException e) {
            return rejectToken(response, e.getErrorCode(), e.getMessage());
        } catch (RuntimeException e) {
            return rejectToken(response, TokenErrorCode.TOKEN_INVALID, null);
        }
        if (UserContext.ROLE_SERVICE.equals(result.role())) {
            // 服务令牌只能走特殊通道，不允许调用业务接口
            return rejectToken(response, TokenErrorCode.AUDIENCE_MISMATCH, null);
        }
        UserContext.setUserId(result.subjectId());
        UserContext.setRole(result.role());
        return true;
    }

    /**
     * 验收通知接口鉴权：优先校验服务间令牌 {@code X-Acceptance-Token}；
     * 未携带时回退到社区/管理员 Bearer 令牌，其他角色与匿名请求一律拒绝。
     */
    private boolean handleAcceptance(HttpServletRequest request, HttpServletResponse response) throws Exception {
        String serviceToken = request.getHeader("X-Acceptance-Token");
        if (serviceToken != null && acceptanceServiceToken != null && !acceptanceServiceToken.isBlank()
                && MessageDigest.isEqual(
                        serviceToken.getBytes(StandardCharsets.UTF_8),
                        acceptanceServiceToken.getBytes(StandardCharsets.UTF_8))) {
            UserContext.setRole(UserContext.ROLE_SERVICE);
            return true;
        }

        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return reject(response, 401, "验收通知接口需要服务间令牌或登录态");
        }
        Claims claims;
        try {
            claims = jwtUtil.parse(header.substring(BEARER_PREFIX.length()).trim());
        } catch (Exception e) {
            return reject(response, 401, "登录状态已过期，请重新登录");
        }
        if (tokenBlacklistService.isRevoked(claims.getId())) {
            return reject(response, 401, "登录状态已失效，请重新登录");
        }
        String role = claims.get("role", String.class);
        Long userId = Long.valueOf(claims.getSubject());
        if (UserContext.ROLE_COMMUNITY.equals(role)) {
            CommunityUser staff = communityUserService.getById(userId);
            if (staff == null || Integer.valueOf(0).equals(staff.getStatus())) {
                return reject(response, 401, "该社区账号已停用，请联系管理员");
            }
        } else if (UserContext.ROLE_ADMIN.equals(role)) {
            AdminUser admin = adminUserService.getById(userId);
            if (admin == null || Integer.valueOf(0).equals(admin.getStatus())) {
                return reject(response, 401, "该管理员账号已停用，请重新登录");
            }
        } else {
            return reject(response, 403, "验收通知接口仅社区/管理员可访问");
        }
        UserContext.setUserId(userId);
        UserContext.setRole(role);
        return true;
    }

    /**
     * 密钥中转鉴权：只认内部令牌 {@code X-Key-Relay-Token}。
     * 令牌未配置或不一致时一律 401，绝不允许匿名代理转发。
     */
    private boolean handleKeyRelay(HttpServletRequest request, HttpServletResponse response) throws Exception {
        String configured = keyVaultProperties.getRelayToken();
        if (configured == null || configured.isBlank()) {
            return reject(response, 401, "密钥中转未启用或未配置内部令牌");
        }
        String token = request.getHeader("X-Key-Relay-Token");
        if (token == null || !MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8), configured.getBytes(StandardCharsets.UTF_8))) {
            return reject(response, 401, "密钥中转内部令牌无效");
        }
        UserContext.setRole(UserContext.ROLE_SERVICE);
        return true;
    }

    /**
     * SOS 接口的可选身份解析：携带合法 Bearer 令牌时写入 UserContext，
     * 让控制器走「登录用户归属校验」分支；无令牌或令牌无效则保持匿名，由设备签名通道校验。
     */
    private void applyOptionalSosUser(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return;
        }
        try {
            Claims claims = jwtUtil.parse(header.substring(BEARER_PREFIX.length()).trim());
            if (tokenBlacklistService.isRevoked(claims.getId())) {
                return;
            }
            String role = claims.get("role", String.class);
            if (role == null) {
                role = UserContext.ROLE_FAMILY;
            }
            if (!UserContext.ROLE_FAMILY.equals(role) && !UserContext.ROLE_ELDER.equals(role)
                    && !UserContext.ROLE_COMMUNITY.equals(role) && !UserContext.ROLE_ADMIN.equals(role)) {
                return;
            }
            UserContext.setUserId(Long.valueOf(claims.getSubject()));
            UserContext.setRole(role);
        } catch (Exception e) {
            // 匿名呼救不因令牌无效而拒绝
        }
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
    }

    /** 老人端专属接口：待确认提醒查询、语音确认、照片核验、数字人播报、数字孪生快照。 */
    private boolean isElderApi(String uri) {
        return uri.startsWith("/api/voice/")
                || uri.startsWith("/api/elder/")
                || uri.startsWith("/api/avatar/")
                || uri.startsWith("/api/evidence/")
                || uri.startsWith("/api/twin/")
                || "/api/record/pending".equals(uri);
    }

    private boolean reject(HttpServletResponse response, int status, String message) throws Exception {
        UserContext.clear();
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":" + status + ",\"message\":\"" + message + "\",\"data\":null}");
        return false;
    }

    /** 是否启用统一令牌校验（{@code app.token.mode=v2}） */
    private boolean isTokenV2() {
        return tokenProperties != null && "v2".equalsIgnoreCase(tokenProperties.getMode());
    }

    /** 403 拒绝：v1 保持原响应体，v2 输出统一错误码 FORBIDDEN */
    private boolean rejectForbidden(HttpServletResponse response, String message) throws Exception {
        if (isTokenV2()) {
            return rejectToken(response, TokenErrorCode.FORBIDDEN, message);
        }
        return reject(response, 403, message);
    }

    /** 账号停用：v1 保持 401 原响应体，v2 输出 ACCOUNT_DISABLED（前端不跳登录页） */
    private boolean rejectAccountDisabled(HttpServletResponse response, String message) throws Exception {
        if (isTokenV2()) {
            return rejectToken(response, TokenErrorCode.ACCOUNT_DISABLED, message);
        }
        return reject(response, 401, message);
    }

    /**
     * 统一错误响应体（设计文档 §5.1）：{@code {code, message, requestId}}。
     * <p>
     * {@code requestId} 取自 {@link TraceIdFilter} 写入 MDC 的链路标识，便于把前端报错直接定位到日志。
     */
    private boolean rejectToken(HttpServletResponse response, TokenErrorCode code, String message) throws Exception {
        UserContext.clear();
        String text = message == null || message.isBlank() ? code.defaultMessage() : message;
        String requestId = MDC.get(TraceIdFilter.TRACE_ID);
        response.setStatus(code.httpStatus());
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":\"" + code.name() + "\",\"message\":\"" + text
                + "\",\"requestId\":\"" + (requestId == null ? "" : requestId) + "\",\"data\":null}");
        return false;
    }
}
