package ru.ravel.ultracker.access.service

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import ru.ravel.ultracker.access.security.AuthenticatedPrincipal
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

data class IntegrationChange(
    val actorId: String,
    val channel: String,
    val integrationId: String,
    val action: String,
    val targetType: String,
    val targetId: String
)

fun AuthenticatedPrincipal.restChange(action: String, targetType: String, targetId: String): IntegrationChange =
    IntegrationChange(user.id.toString(), "REST API", integrationId ?: "OIDC", action, targetType, targetId)

@Service
class IntegrationAudit(private val jdbc: JdbcTemplate) {
    fun record(change: IntegrationChange) {
        jdbc.update(
            """
            INSERT INTO integration_audit_events (id, actor_id, channel, integration_id, action, target_type, target_id, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            UUID.randomUUID(), UUID.fromString(change.actorId), change.channel, change.integrationId,
            change.action, change.targetType, change.targetId, OffsetDateTime.now(ZoneOffset.UTC)
        )
    }

    fun clear() {
        jdbc.update("DELETE FROM integration_audit_events")
    }
}
