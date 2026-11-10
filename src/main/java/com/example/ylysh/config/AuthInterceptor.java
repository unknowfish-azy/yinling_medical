package com.example.ylysh.config;

import com.example.ylysh.common.UserContext;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;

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

    private final JwtUtil jwtUtil;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        // SOS 触发接口放行：不校验 token，设备端/老人端均可直接呼救
        if ("POST".equalsIgnoreCase(request.getMethod()) && SOS_API.equals(request.getRequestURI())) {
            return true;
        }
        // IoT 设备上报放行：设备侧只携带 deviceSn，由业务层校验设备合法性
        if ("POST".equalsIgnoreCase(request.getMethod()) && IOT_REPORT_API.equals(request.getRequestURI())) {
            return true;
        }

        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return reject(response, 401, "未登录，请先登录");
        }

        String token = header.substring(BEARER_PREFIX.length()).trim();
        Claims claims;
        try {
            claims = jwtUtil.parse(token);
        } catch (Exception e) {
            return reject(response, 401, "登录状态已过期，请重新登录");
        }

        String role = claims.get("role", String.class);
        // 兼容改造前签发的家属端令牌（无 role 声明）
        if (role == null) {
            role = UserContext.ROLE_FAMILY;
        }
        if (!UserContext.ROLE_FAMILY.equals(role) && !UserContext.ROLE_ELDER.equals(role)
                && !UserContext.ROLE_COMMUNITY.equals(role)) {
            return reject(response, 401, "登录状态无效，请重新登录");
        }

        UserContext.setUserId(Long.valueOf(claims.getSubject()));
        UserContext.setRole(role);

        boolean communityApi = request.getRequestURI().startsWith("/api/community/");
        // 社区端与家属端/老人端接口完全隔离，避免跨端越权
        if (UserContext.ROLE_COMMUNITY.equals(role)) {
            if (!communityApi) {
                return reject(response, 403, "该接口仅家属端/老人端可访问，请切换对应端登录");
            }
            return true;
        }
        if (communityApi) {
            return reject(response, 403, "该接口仅社区工作台可访问，请使用社区账号登录");
        }

        boolean elderApi = isElderApi(request.getRequestURI());
        if (UserContext.ROLE_ELDER.equals(role) && !elderApi) {
            return reject(response, 403, "该接口仅家属端可访问，请登录家属端");
        }
        if (UserContext.ROLE_FAMILY.equals(role) && elderApi) {
            return reject(response, 403, "该接口仅老人端可访问，请登录老人端");
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
    }

    /** 老人端专属接口：待确认提醒查询、语音确认、照片核验、数字人播报。 */
    private boolean isElderApi(String uri) {
        return uri.startsWith("/api/voice/")
                || uri.startsWith("/api/elder/")
                || uri.startsWith("/api/avatar/")
                || uri.startsWith("/api/evidence/")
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
}
