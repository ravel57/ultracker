package ru.ravel.ultracker.access.security

import ru.ravel.ultracker.access.domain.UserEntity
import ru.ravel.ultracker.access.repository.UserRepository
import ru.ravel.ultracker.common.ForbiddenException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

data class AuthenticatedPrincipal(
    val user: UserEntity,
    val allowedWorkspaceIds: Set<UUID>?, // null = unrestricted by token scope
    val integrationId: String? = null,
    val allowedProjectIds: Set<UUID>? = null
)

@Service
class CurrentUserService(
    private val userRepository: UserRepository
) {

    @Transactional
    fun requireCurrentPrincipal(): AuthenticatedPrincipal {
        val auth = SecurityContextHolder.getContext().authentication
            ?: throw ForbiddenException("Authentication required")

        (auth.principal as? AuthenticatedPrincipal)?.let { return it }

        val jwt = auth.principal as? Jwt
            ?: throw ForbiddenException("JWT authentication required")

        val sub = jwt.subject ?: throw ForbiddenException("JWT subject claim missing")
        val email = (jwt.getClaimAsString("email") ?: "$sub@ultracker.local").lowercase()
        val displayName = jwt.getClaimAsString("name")
            ?: jwt.getClaimAsString("preferred_username")
            ?: email.substringBefore("@")
        val preferredUsername = jwt.getClaimAsString("preferred_username")
            ?: email.substringBefore("@")

        val user = userRepository.findByOidcSub(sub)
            ?: provisionUser(sub, email, preferredUsername, displayName)

        if (!user.enabled) throw ForbiddenException("Account is disabled")

        val scopedWorkspaceClaim = jwt.getClaimAsStringList("ultracker_workspaces")
        val allowedWorkspaces = scopedWorkspaceClaim
            ?.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }
            ?.toSet()

        return AuthenticatedPrincipal(
            user = user,
            allowedWorkspaceIds = allowedWorkspaces
        )
    }

    private fun provisionUser(
        oidcSub: String,
        email: String,
        preferredHandle: String,
        displayName: String
    ): UserEntity {
        val baseHandle = preferredHandle
            .lowercase()
            .replace(Regex("[^a-z0-9_.-]"), "")
            .ifBlank { "user" }
            .take(48)

        var candidate = baseHandle
        var suffix = 1
        while (userRepository.existsByHandleIgnoreCase(candidate)) {
            candidate = "${baseHandle.take(42)}-$suffix"
            suffix++
        }

        return userRepository.save(
            UserEntity(
                oidcSub = oidcSub,
                email = email,
                handle = candidate,
                displayName = displayName
            )
        )
    }
}
