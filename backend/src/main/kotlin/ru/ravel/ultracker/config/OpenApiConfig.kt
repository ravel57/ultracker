package ru.ravel.ultracker.config

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.security.SecurityScheme
import org.springdoc.core.models.GroupedOpenApi
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class OpenApiConfig {

    @Bean
    fun ultrackerOpenApi(): OpenAPI {
        val bearerSchemeName = "bearerAuth"
        val cookieSchemeName = "sessionCookie"
        return OpenAPI()
            .info(
                Info()
                    .title("ULTracker API")
                    .version("1.0")
                    .description("REST API для пространств, проектов, задач, досок, интерактивного холста, учётных записей и токенов ULTracker.")
            )
            .components(
                Components()
                    .addSecuritySchemes(
                        bearerSchemeName,
                        SecurityScheme()
                            .type(SecurityScheme.Type.HTTP)
                            .scheme("bearer")
                            .bearerFormat("JWT")
                            .description("OAuth2 / JWT для публичного API. Маршруты задач также принимают REST-токен ULTracker с разрешением issues:read или issues:write для соответствующей операции.")
                    )
                    .addSecuritySchemes(
                        cookieSchemeName,
                        SecurityScheme()
                            .type(SecurityScheme.Type.APIKEY)
                            .`in`(SecurityScheme.In.COOKIE)
                            .name("SESSION")
                            .description("Сессионная cookie (устанавливается через POST /api/auth/login)")
                    )
            )
    }

    @Bean
    fun allApiGroup(): GroupedOpenApi = GroupedOpenApi.builder()
        .group("all")
        .pathsToMatch("/api/**", "/mcp", "/mcp/**", "/.well-known/oauth-protected-resource")
        .build()

    @Bean
    fun publicV1ApiGroup(): GroupedOpenApi = GroupedOpenApi.builder()
        .group("public-v1")
        .displayName("Public REST API v1 (/api/v1/**)")
        .pathsToMatch("/api/v1/**")
        .build()

    @Bean
    fun appUiApiGroup(): GroupedOpenApi = GroupedOpenApi.builder()
        .group("app-ui")
        .displayName("Web App & Auth (/api/auth/**, /api/ui/**)")
        .pathsToMatch("/api/auth/**", "/api/ui/**")
        .build()

    @Bean
    fun mcpApiGroup(): GroupedOpenApi = GroupedOpenApi.builder()
        .group("mcp")
        .displayName("MCP Streamable HTTP (/mcp)")
        .pathsToMatch("/mcp", "/mcp/**", "/.well-known/oauth-protected-resource")
        .build()
}
