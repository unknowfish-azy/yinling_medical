package com.example.ylysh.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 3 接口契约：/swagger-ui.html 在线查看，/v3/api-docs 供前端生成类型。
 * <p>
 * 所有 /api 接口使用 Bearer JWT，点击右上角 Authorize 填入登录返回的令牌即可调试。
 */
@Configuration
public class OpenApiConfig {

    private static final String SECURITY_SCHEME = "bearerAuth";

    @Bean
    public OpenAPI yinlingMedGuardOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("灵犀守护 API")
                        .version("v1.0")
                        .description("适老化用药安全与社区协同关怀系统。三端接口按令牌中的 role 隔离："
                                + "family-家属端、elder-老人端、community-社区工作台。"
                                + "统一返回体 {code, message, data}，code=0 表示成功。"))
                .components(new Components().addSecuritySchemes(SECURITY_SCHEME,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("登录接口返回的 token，请求头格式：Authorization: Bearer <token>")))
                .addSecurityItem(new SecurityRequirement().addList(SECURITY_SCHEME));
    }
}
