package ru.ravel.ultracker.mcp

import org.springframework.beans.factory.annotation.Value
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtValidators
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.stereotype.Component
import ru.ravel.ultracker.access.repository.UserRepository
import ru.ravel.ultracker.web.UiWorkspaceStore
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

internal val MCP_OPERATIONS = setOf("issues:read", "issues:write", "comments:write", "links:write", "boards:read", "search:read")

@Component
class McpOidcTokens(
    private val users: UserRepository,
    private val store: UiWorkspaceStore,
    @Value("\${ultracker.mcp.oidc-issuer:}") val issuer: String,
    @Value("\${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") jwkSetUri: String,
    @Value("\${ultracker.mcp.oidc-client-id:ultracker-mcp}") private val clientId: String,
    @Value("\${ultracker.mcp.subject-bindings:}") subjectBindings: String
) {
    private val bindings = subjectBindings.split(',').filter(String::isNotBlank).associate { binding ->
        val (subject, userId) = binding.split('=', limit = 2).also { require(it.size == 2) }
        subject.trim() to UUID.fromString(userId.trim())
    }
    private val decoder = issuer.takeIf(String::isNotBlank)?.let {
        val standard = JwtValidators.createDefaultWithIssuer(it)
        NimbusJwtDecoder.withJwkSetUri(jwkSetUri).jwsAlgorithm(SignatureAlgorithm.RS256).build().apply {
            setJwtValidator { jwt ->
                val valid = standard.validate(jwt)
                if (valid.hasErrors()) valid
                else if (store.mcpAudience !in jwt.audience.orEmpty() || jwt.expiresAt == null ||
                    jwt.getClaimAsString("azp") != clientId || jwt.getClaimAsString("typ") != "Bearer") {
                    OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token"))
                } else OAuth2TokenValidatorResult.success()
            }
        }
    }

    fun authenticate(rawToken: String): McpAuthContext? {
        val jwt = try { decoder?.decode(rawToken) } catch (_: JwtException) { null } ?: return null
        val subject = jwt.subject?.takeIf(String::isNotBlank) ?: return null
        val account = bindings[subject]?.let { users.findById(it).orElse(null) }
            ?: users.findByOidcSub(subject) ?: return null
        val actorId = account.id.toString()
        val claimedWorkspaces = jwt.getClaimAsStringList("ultracker_workspaces").orEmpty().toSet()
        val operations = jwt.getClaimAsString("scope").orEmpty().split(Regex("\\s+")).toSet().intersect(MCP_OPERATIONS)
        return synchronized(store) {
            val actor = store.getUser(actorId)?.takeIf { account.enabled && it.enabled } ?: return@synchronized null
            val allowed = store.accessibleWorkspaces(actorId).map { it.id }.filter { it in claimedWorkspaces }.toSet()
            if (operations.isEmpty()) return@synchronized null
            val fingerprint = MessageDigest.getInstance("SHA-256").digest("$issuer/$clientId/$subject".toByteArray())
            McpAuthContext(actor.id, actor.handle, "oidc-" + HexFormat.of().formatHex(fingerprint).take(48),
                clientId, "oidc", allowed, operations)
        }
    }
}
