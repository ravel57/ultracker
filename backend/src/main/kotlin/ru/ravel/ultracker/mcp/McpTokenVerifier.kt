package ru.ravel.ultracker.mcp

import org.springframework.stereotype.Service
import ru.ravel.ultracker.access.security.IntegrationTokenService
import ru.ravel.ultracker.access.security.InvalidIntegrationToken
import ru.ravel.ultracker.web.UiWorkspaceStore

class McpAuthException(val statusCode: Int, message: String) : RuntimeException(message)

data class McpAuthContext(
    val actorId: String,
    val actorHandle: String,
    val tokenId: String,
    val tokenName: String,
    val profile: String,
    val allowedWorkspaceIds: Set<String>,
    val allowedOperations: Set<String>,
    val allowedProjectIds: Set<String>? = null
) {
    fun hasAnyScope(vararg scopes: String): Boolean = scopes.any { it in allowedOperations }

    fun requireAnyScope(vararg scopes: String) {
        if (!hasAnyScope(*scopes)) {
            throw McpAuthException(
                403,
                "Токен «$tokenName» (профиль $profile) не имеет разрешения: ${scopes.joinToString(" или ")}."
            )
        }
    }

    fun isProjectAllowed(projectId: String): Boolean = allowedProjectIds?.contains(projectId) ?: true

    fun isWorkspaceAllowed(workspaceId: String): Boolean = workspaceId in allowedWorkspaceIds
}


@Service
class McpTokenVerifier(
    private val tokens: IntegrationTokenService,
    private val store: UiWorkspaceStore,
    private val oidc: McpOidcTokens
) {
    fun authenticate(authorizationHeader: String?): McpAuthContext {
        val header = authorizationHeader?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?: throw McpAuthException(401, "Требуется заголовок Authorization: Bearer <MCP JWT>.")
        val raw = header.substring(7).trim()
        val grant = try {
            tokens.authenticate(raw, "MCP")
        } catch (error: InvalidIntegrationToken) {
            if (error.wrongChannel) throw McpAuthException(403, "Токен выпущен для другого канала.")
            throw McpAuthException(401, "Недействительный MCP-токен.")
        } ?: return oidc.authenticate(raw) ?: throw McpAuthException(401, "Недействительный MCP-токен.")
        val token = grant.token
        val actor = store.getUser(token.subjectUserId)
            ?: throw McpAuthException(401, "Субъект токена не найден.")
        return McpAuthContext(actor.id, actor.handle, token.id, token.name, token.profile, grant.workspaces, grant.operations, grant.projectIds)
    }
}
