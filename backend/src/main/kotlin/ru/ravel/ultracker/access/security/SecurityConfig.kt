package ru.ravel.ultracker.access.security

import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource
import ru.ravel.ultracker.access.api.ISSUE_ARCHIVE_PATH
import ru.ravel.ultracker.access.api.PROJECT_SETTINGS_PATH
import ru.ravel.ultracker.access.api.PROJECT_DEFAULTS_PATH
import ru.ravel.ultracker.access.api.PROJECT_BOARDS_PATH
import ru.ravel.ultracker.access.api.PROJECT_BOARD_PATH
import ru.ravel.ultracker.access.api.PROJECT_BOARD_MOVE_PATH
import ru.ravel.ultracker.access.api.PROJECT_CANVASES_PATH
import ru.ravel.ultracker.access.api.PROJECT_CANVAS_PATH
import ru.ravel.ultracker.access.api.PROJECT_FIELDS_PATH
import ru.ravel.ultracker.access.api.PROJECT_FIELD_PATH
import ru.ravel.ultracker.access.api.ISSUE_CHECKLIST_PATH
import ru.ravel.ultracker.access.api.ISSUE_COMMENT_PATH
import ru.ravel.ultracker.access.api.ISSUE_COMMENTS_PATH
import ru.ravel.ultracker.access.api.ISSUE_LINK_PATH
import ru.ravel.ultracker.access.api.ISSUE_LINKS_PATH
import ru.ravel.ultracker.access.api.ISSUE_DETAIL_PATH
import ru.ravel.ultracker.access.api.ISSUE_LIST_PATH
import ru.ravel.ultracker.access.api.ISSUE_STATUS_PATH

@Configuration
@EnableWebSecurity
class SecurityConfig(
    @Value("\${ultracker.cors.allowed-origins:http://localhost:5173,http://localhost:8080,http://localhost:8088}")
    private val allowedOriginsRaw: String
) {

    @Bean
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder()

    @Bean
    fun authenticationManager(config: AuthenticationConfiguration): AuthenticationManager =
        config.authenticationManager

    @Bean
    @Order(1)
    fun externalApiSecurityFilterChain(
        http: HttpSecurity,
        jwtDecoder: JwtDecoder,
        integrations: RestIntegrationAuthentication
    ): SecurityFilterChain {
        val paths = PathPatternRequestMatcher.withDefaults()
        val oidc = JwtAuthenticationProvider(jwtDecoder)
        val readPaths = listOf(
            ISSUE_LIST_PATH, ISSUE_DETAIL_PATH, ISSUE_CHECKLIST_PATH, ISSUE_COMMENTS_PATH, ISSUE_LINKS_PATH, "/api/v1/me", "/api/v1/workspaces",
            "/api/v1/workspaces/{workspaceId}", "/api/v1/workspaces/{workspaceId}/members",
            "/api/v1/workspaces/{workspaceId}/projects", "/api/v1/projects/{projectId}",
            "/api/v1/projects/{projectId}/members", PROJECT_SETTINGS_PATH, PROJECT_BOARDS_PATH, PROJECT_BOARD_PATH,
            PROJECT_CANVASES_PATH, PROJECT_CANVAS_PATH, PROJECT_FIELDS_PATH
        ).map { paths.matcher(HttpMethod.GET, it) }
        val writePaths = listOf(
            paths.matcher(HttpMethod.POST, ISSUE_LIST_PATH), paths.matcher(HttpMethod.PATCH, ISSUE_STATUS_PATH),
            paths.matcher(HttpMethod.PUT, ISSUE_CHECKLIST_PATH), paths.matcher(HttpMethod.PATCH, ISSUE_DETAIL_PATH),
            paths.matcher(HttpMethod.PATCH, ISSUE_ARCHIVE_PATH), paths.matcher(HttpMethod.POST, PROJECT_BOARD_MOVE_PATH),
            paths.matcher(HttpMethod.POST, PROJECT_CANVASES_PATH), paths.matcher(HttpMethod.PATCH, PROJECT_CANVAS_PATH),
            paths.matcher(HttpMethod.DELETE, PROJECT_CANVAS_PATH)
        )
        val commentPaths = listOf(
            paths.matcher(HttpMethod.POST, ISSUE_COMMENTS_PATH), paths.matcher(HttpMethod.PATCH, ISSUE_COMMENT_PATH),
            paths.matcher(HttpMethod.DELETE, ISSUE_COMMENT_PATH)
        )
        val linkPaths = listOf(paths.matcher(HttpMethod.POST, ISSUE_LINKS_PATH), paths.matcher(HttpMethod.DELETE, ISSUE_LINK_PATH))
        val adminPaths = listOf(
            paths.matcher(HttpMethod.PATCH, PROJECT_DEFAULTS_PATH), paths.matcher(HttpMethod.POST, PROJECT_BOARDS_PATH),
            paths.matcher(HttpMethod.PATCH, PROJECT_BOARD_PATH), paths.matcher(HttpMethod.DELETE, PROJECT_BOARD_PATH),
            paths.matcher(HttpMethod.POST, PROJECT_FIELDS_PATH), paths.matcher(HttpMethod.PATCH, PROJECT_FIELD_PATH),
            paths.matcher(HttpMethod.POST, "/api/v1/workspaces/{workspaceId}/projects"),
            paths.matcher(HttpMethod.PATCH, "/api/v1/workspaces/{workspaceId}/members/{userId}"),
            paths.matcher(HttpMethod.POST, "/api/v1/workspaces/{workspaceId}/transfer-ownership"),
            paths.matcher(HttpMethod.GET, "/api/v1/workspaces/{workspaceId}/invitations"),
            paths.matcher(HttpMethod.POST, "/api/v1/workspaces/{workspaceId}/invitations"),
            paths.matcher(HttpMethod.PATCH, "/api/v1/projects/{projectId}"),
            paths.matcher(HttpMethod.PUT, "/api/v1/projects/{projectId}/members/{userId}"),
            paths.matcher(HttpMethod.DELETE, "/api/v1/projects/{projectId}/members/{userId}")
        )
        return http
            .securityMatcher("/api/v1/**")
            .csrf { it.disable() }
            .cors { it.configurationSource(corsConfigurationSource()) }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { it.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll().anyRequest().authenticated() }
            .oauth2ResourceServer { oauth2 ->
                oauth2.authenticationManagerResolver { request ->
                    val operations = when {
                        readPaths.any { it.matches(request) } -> setOf("issues:read")
                        writePaths.any { it.matches(request) } -> setOf("issues:write")
                        commentPaths.any { it.matches(request) } -> setOf("comments:write")
                        linkPaths.any { it.matches(request) } -> setOf("links:write")
                        adminPaths.any { it.matches(request) } -> setOf("workspace:admin")
                        else -> emptySet()
                    }
                    AuthenticationManager { authentication ->
                        val bearer = authentication as BearerTokenAuthenticationToken
                        val principal = integrations.authenticate(bearer.token, operations)
                        if (principal == null) oidc.authenticate(authentication)
                            ?: throw InvalidBearerTokenException("Invalid bearer token")
                        else UsernamePasswordAuthenticationToken.authenticated(principal, null, emptyList())
                    }
                }
            }
            .build()
    }

    @Bean
    @Order(2)
    fun appAndSpaSecurityFilterChain(http: HttpSecurity, webOidc: WebOidcLogin): SecurityFilterChain {
        webOidc.configure(http)
        http
            .csrf { it.disable() }
            .cors { it.configurationSource(corsConfigurationSource()) }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED) }
            .authorizeHttpRequests { auth ->
                auth
                    .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                    .requestMatchers("/api/auth/**").permitAll()
                    .requestMatchers("/mcp", "/mcp/**", "/.well-known/oauth-protected-resource").permitAll()
                    .requestMatchers("/api/ui/**").authenticated()
                    .requestMatchers("/api/**").authenticated()
                    .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                    .requestMatchers("/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml", "/swagger-ui/**", "/swagger-ui.html", "/webjars/**").permitAll()
                    .anyRequest().permitAll()
            }
            .exceptionHandling { ex ->
                ex.authenticationEntryPoint { _, response, _ ->
                    response.status = HttpServletResponse.SC_UNAUTHORIZED
                    response.contentType = MediaType.APPLICATION_JSON_VALUE
                    response.characterEncoding = "UTF-8"
                    response.writer.write("""{"ok":false,"error":"Требуется вход в систему."}""")
                }
            }

        return http.build()
    }

    @Bean
    fun corsConfigurationSource(): CorsConfigurationSource {
        val config = CorsConfiguration()
        config.allowedOrigins = allowedOriginsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        config.allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
        config.allowedHeaders = listOf("Authorization", "Content-Type", "Idempotency-Key", "Mcp-Session-Id", "MCP-Protocol-Version", "Accept")
        config.exposedHeaders = listOf("Mcp-Session-Id", "WWW-Authenticate", "Idempotency-Replayed", "Location")
        config.allowCredentials = true

        val source = UrlBasedCorsConfigurationSource()
        source.registerCorsConfiguration("/**", config)
        return source
    }
}
