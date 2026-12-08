package ru.ravel.ultracker.access.security

import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException
import org.springframework.stereotype.Service
import ru.ravel.ultracker.access.repository.UserRepository
import java.util.UUID

@Service
class RestIntegrationAuthentication(
    private val tokens: IntegrationTokenService,
    private val users: UserRepository
) {
    fun authenticate(value: String, operations: Set<String>): AuthenticatedPrincipal? {
        val grant = try {
            tokens.authenticate(value, "REST API")
        } catch (_: InvalidIntegrationToken) {
            throw InvalidBearerTokenException("Integration token is not valid for the REST API")
        } ?: return null
        if (operations.none { it in grant.operations }) {
            throw InvalidBearerTokenException("Integration token lacks the required permission")
        }
        val user = users.findById(UUID.fromString(grant.token.subjectUserId)).orElse(null)?.takeIf { it.enabled }
            ?: throw InvalidBearerTokenException("Integration token subject is unavailable")
        return AuthenticatedPrincipal(user, grant.workspaces.map(UUID::fromString).toSet(), grant.token.id, grant.projectIds?.map(UUID::fromString)?.toSet())
    }
}
