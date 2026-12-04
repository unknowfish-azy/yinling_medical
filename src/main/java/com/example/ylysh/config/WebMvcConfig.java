package com.example.ylysh.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;

/**
 * 家属端与老人端接口统一鉴权（按 token 中的 role 隔离），登录注册接口放行。
 * <p>
 * 另外负责单页应用的路由回退（见 {@link SpaIndexResolver}）。
 */
@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                // SSE 使用 EventSource，无法自定义请求头，改由接口内部手动校验 query 中的 token
                .excludePathPatterns("/api/auth/**", "/api/events/**",
                        "/api/community/auth/**", "/api/admin/auth/**");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // 前端用 history 模式：/tasks、/agent 这类地址刷新时后端没有同名资源，
        // 交给下面的 resolver 回退到 index.html，由前端路由决定渲染哪一页。
        registry.addResourceHandler("/**")
                .addResourceLocations("classpath:/static/")
                .resourceChain(true)
                .addResolver(new SpaIndexResolver());
    }

    /**
     * 静态资源找不到时回退到 index.html；接口与监控前缀保持 404 语义，不被伪装成首页。
     * <p>
     * 控制器的优先级高于资源处理器，因此 {@code /api/**}、{@code /healthz} 等
     * 已注册的接口不会被这里截走，只有「真的没有对应资源」的 GET 才会走到回退。
     */
    static class SpaIndexResolver extends PathResourceResolver {

        private static final String INDEX = "/static/index.html";

        /** 这些前缀必须保持原语义：接口 404 就是 404，不能返回一个 HTML 首页 */
        private static final String[] BACKEND_PREFIXES = {
                "api/", "backend/", "actuator/", "assets/", "swagger-ui", "v3/api-docs"
        };

        @Override
        protected Resource getResource(String resourcePath, Resource location) throws IOException {
            Resource requested = location.createRelative(resourcePath);
            if (requested.exists() && requested.isReadable()) {
                return requested;
            }
            if (isBackendPath(resourcePath) || looksLikeFile(resourcePath)) {
                return null;
            }
            Resource index = new ClassPathResource(INDEX);
            return index.exists() ? index : null;
        }

        private static boolean isBackendPath(String resourcePath) {
            for (String prefix : BACKEND_PREFIXES) {
                if (resourcePath.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }

        /** 带扩展名的请求是静态文件（js/css/png…），找不到就该 404，不能回首页 */
        private static boolean looksLikeFile(String resourcePath) {
            int slash = resourcePath.lastIndexOf('/');
            return resourcePath.indexOf('.', slash + 1) > 0;
        }
    }
}
