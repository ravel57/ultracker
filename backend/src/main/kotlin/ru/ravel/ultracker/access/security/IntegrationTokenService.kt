package ru.ravel.ultracker.access.security

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.MACVerifier
import com.nimbusds.jwt.SignedJWT
import org.springframework.stereotype.Service
import ru.ravel.ultracker.web.UiToken
import ru.ravel.ultracker.web.UiWorkspaceStore
import java.security.MessageDigest
import java.time.Instant

internal const val REST_TOKEN_AUDIENCE = "https://api.ultracker.local/v1"

data class IntegrationGrant(
    val token: UiToken,
    val workspaces: Set<String>,
    val operations: Set<String>,
    val projectIds: Set<String>?
)

class InvalidIntegrationToken(val wrongChannel: Boolean = false) : RuntimeException("Недействительный интеграционный токен.")

@Service
class IntegrationTokenService(private val store: UiWorkspaceStore) {
    fun authenticate(value: String, channel: String): IntegrationGrant? = synchronized(store) {
        val jwt = runCatching { SignedJWT.parse(value) }.getOrNull() ?: return@synchronized null
        val claims = runCatching { jwt.jwtClaimsSet }.getOrNull() ?: return@synchronized null
        val record = store.tokens.find { it.id == claims.jwtid } ?: return@synchronized null
        val audience = if (record.channel == "MCP") store.mcpAudience else REST_TOKEN_AUDIENCE
        val now = Instant.now()
        if (record.revoked || record.audience != audience ||
            !Instant.parse(record.expiresAt).isAfter(now) ||
            !MessageDigest.isEqual(record.tokenValue.toByteArray(), value.toByteArray()) ||
            jwt.header.algorithm != JWSAlgorithm.HS256 || !jwt.verify(MACVerifier(store.jwtSigningSecret)) ||
            claims.issuer != "ultracker" || claims.audience != listOf(audience) ||
            claims.expirationTime?.toInstant()?.isAfter(now) != true
        ) throw InvalidIntegrationToken()

        if (record.channel != channel) throw InvalidIntegrationToken(wrongChannel = true)
        if (store.getUser(record.subjectUserId)?.enabled != true) throw InvalidIntegrationToken()
        val workspaces = claims.getStringListClaim("workspace_ids").orEmpty().toSet()
            .intersect(record.workspaceIds.toSet())
            .filter { store.getWorkspaceRole(record.subjectUserId, it) != null }.toSet()
        val operations = claims.getStringClaim("scope").orEmpty().split(Regex("\\s+")).toSet()
            .intersect(record.operations.toSet())
        val claimsProjects = claims.getStringListClaim("project_ids")?.toSet()
        val projectIds = if (claimsProjects == null && record.projectIds == null) null
            else claimsProjects.orEmpty().intersect(record.projectIds.orEmpty().toSet())
        IntegrationGrant(record, workspaces, operations, projectIds)
    }
}
