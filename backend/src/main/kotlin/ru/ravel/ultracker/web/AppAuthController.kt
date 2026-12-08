package ru.ravel.ultracker.web

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.AuthenticationException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.web.bind.annotation.*
import ru.ravel.ultracker.access.security.UltrackerUserPrincipal
import ru.ravel.ultracker.access.security.WebOidcLogin

data class LoginRequest(
    val username: String = "",
    val password: String = ""
)

data class SetupAdminRequest(
    val name: String = "",
    val handle: String = "",
    val email: String = "",
    val password: String = "",
    val workspaceName: String = ""
)

@Tag(name = "Auth", description = "Первичная настройка, вход, выход и состояние текущей сессии")
@RestController
@RequestMapping("/api/auth")
class AppAuthController(
    private val authenticationManager: AuthenticationManager,
    private val store: UiWorkspaceStore,
    private val webOidc: WebOidcLogin
) {
    private val securityContextRepository = HttpSessionSecurityContextRepository()

    @Operation(summary = "Статус текущей сессии и флаг первичной настройки")
    @ApiResponse(
        responseCode = "200", description = "Состояние сессии",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiSessionStatusResponse::class))]
    )
    @GetMapping("/me")
    fun me(): Map<String, Any?> {
        val principal = currentPrincipalOrNull()
        val user = principal?.let { store.getUser(it.userId) }?.takeIf { it.enabled }
        return mapOf(
            "authenticated" to (user != null),
            "needsSetup" to store.needsInitialSetup(),
            "oidcEnabled" to webOidc.enabled,
            "user" to user
        )
    }

    @Operation(summary = "Создать первого администратора и рабочее пространство")
    @ApiResponse(
        responseCode = "200", description = "Администратор создан, сессия открыта",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiLoginResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Данные настройки отклонены",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(
        responseCode = "409", description = "Система уже настроена",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/setup")
    fun setup(
        @RequestBody req: SetupAdminRequest,
        request: HttpServletRequest,
        response: HttpServletResponse
    ): ResponseEntity<Map<String, Any?>> {
        if (!store.needsInitialSetup()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(
                mapOf("ok" to false, "error" to "Система уже настроена.")
            )
        }
        val res = store.bootstrapFirstAdmin(
            name = req.name,
            handle = req.handle,
            email = req.email,
            rawPassword = req.password,
            workspaceName = req.workspaceName
        )
        if (!res.ok || res.data == null) {
            return ResponseEntity.badRequest().body(
                mapOf("ok" to false, "error" to (res.error ?: "Ошибка создания администратора."))
            )
        }

        val authentication = authenticationManager.authenticate(
            UsernamePasswordAuthenticationToken(res.data.handle, req.password)
        )
        val context = SecurityContextHolder.createEmptyContext()
        context.authentication = authentication
        SecurityContextHolder.setContext(context)
        request.getSession(true)
        securityContextRepository.saveContext(context, request, response)

        return ResponseEntity.ok(
            mapOf(
                "ok" to true,
                "user" to res.data
            )
        )
    }

    @Operation(summary = "Вход по логину или email и паролю")
    @ApiResponse(
        responseCode = "200", description = "Сессия открыта",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiLoginResponse::class))]
    )
    @ApiResponse(
        responseCode = "401", description = "Учётные данные отклонены или учётная запись отключена",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/login")
    fun login(
        @RequestBody req: LoginRequest,
        request: HttpServletRequest,
        response: HttpServletResponse
    ): ResponseEntity<Map<String, Any?>> {
        return try {
            val token = UsernamePasswordAuthenticationToken(req.username.trim(), req.password)
            val authentication = authenticationManager.authenticate(token)
            val context = SecurityContextHolder.createEmptyContext()
            context.authentication = authentication
            SecurityContextHolder.setContext(context)
            request.getSession(true)
            securityContextRepository.saveContext(context, request, response)

            val principal = authentication.principal as UltrackerUserPrincipal
            val user = store.getUser(principal.userId)
            ResponseEntity.ok(
                mapOf(
                    "ok" to true,
                    "user" to user
                )
            )
        } catch (_: AuthenticationException) {
            ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(
                mapOf(
                    "ok" to false,
                    "error" to "Неверный логин или пароль, либо учётная запись отключена."
                )
            )
        }
    }

    @Operation(summary = "Выход и завершение текущей сессии")
    @ApiResponse(
        responseCode = "200", description = "Сессия закрыта",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiLogoutResponse::class))]
    )
    @PostMapping("/logout")
    fun logout(request: HttpServletRequest): Map<String, Any> {
        SecurityContextHolder.clearContext()
        request.getSession(false)?.invalidate()
        return mapOf("ok" to true)
    }

    private fun currentPrincipalOrNull(): UltrackerUserPrincipal? {
        val auth = SecurityContextHolder.getContext().authentication ?: return null
        if (!auth.isAuthenticated) return null
        return auth.principal as? UltrackerUserPrincipal
    }
}
