package ru.ravel.ultasker.web

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.*
import ru.ravel.ultasker.access.security.UltaskerUserPrincipal
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

data class SavedViewDto(
    val id: String,
    val workspaceId: String,
    val name: String,
    val filters: Map<String, Any?>,
    val createdBy: String,
    val createdAt: String
)

data class CreateSavedViewBody(
    val name: String = "",
    val filters: Map<String, Any?> = emptyMap()
)

@Tag(name = "UI Saved Views", description = "Сохранённые представления фильтров и общие ссылки")
@SecurityRequirement(name = "sessionCookie")
@RestController
@RequestMapping("/api/ui")
class SavedViewController(
    private val store: UiWorkspaceStore,
    private val jdbc: JdbcTemplate,
    private val objectMapper: ObjectMapper
) {
    private fun actorId(): String {
        val principal = SecurityContextHolder.getContext().authentication?.principal as? UltaskerUserPrincipal
            ?: throw IllegalStateException("Unauthenticated")
        return principal.userId
    }

    @Operation(summary = "Получить сохранённые представления пространства")
    @GetMapping("/workspaces/{workspaceId}/saved-views")
    fun listSavedViews(@PathVariable workspaceId: String): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        if (store.getWorkspaceRole(uid, workspaceId) == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Нет доступа к пространству."))
        }
        val rows = jdbc.query(
            """
            SELECT id, workspace_id, name, filters_json, created_by, created_at
            FROM saved_views
            WHERE workspace_id = ?
            ORDER BY created_at DESC
            """.trimIndent(),
            { rs, _ ->
                @Suppress("UNCHECKED_CAST")
                val parsed = runCatching {
                    objectMapper.readValue(rs.getString("filters_json"), Map::class.java) as Map<String, Any?>
                }.getOrDefault(emptyMap())
                SavedViewDto(
                    id = rs.getString("id"),
                    workspaceId = rs.getObject("workspace_id", UUID::class.java).toString(),
                    name = rs.getString("name"),
                    filters = parsed,
                    createdBy = rs.getObject("created_by", UUID::class.java).toString(),
                    createdAt = rs.getString("created_at")
                )
            },
            UUID.fromString(workspaceId)
        )
        return ResponseEntity.ok(mapOf("ok" to true, "data" to rows))
    }

    @Operation(summary = "Создать сохранённое представление фильтров")
    @PostMapping("/workspaces/{workspaceId}/saved-views")
    fun createSavedView(
        @PathVariable workspaceId: String,
        @RequestBody body: CreateSavedViewBody
    ): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        if (store.getWorkspaceRole(uid, workspaceId) == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Нет доступа к пространству."))
        }
        val cleanName = body.name.trim()
        if (cleanName.isBlank()) {
            return ResponseEntity.badRequest().body(mapOf("ok" to false, "error" to "Укажите название представления."))
        }
        val id = "sv-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
        val now = Instant.now().toString()
        val json = objectMapper.writeValueAsString(body.filters)
        jdbc.update(
            """
            INSERT INTO saved_views (id, workspace_id, name, filters_json, created_by, created_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            id,
            UUID.fromString(workspaceId),
            cleanName.take(160),
            json,
            UUID.fromString(uid),
            now
        )
        val dto = SavedViewDto(id, workspaceId, cleanName.take(160), body.filters, uid, now)
        return ResponseEntity.status(HttpStatus.CREATED).body(mapOf("ok" to true, "data" to dto))
    }

    @Operation(summary = "Удалить сохранённое представление")
    @DeleteMapping("/workspaces/{workspaceId}/saved-views/{viewId}")
    fun deleteSavedView(
        @PathVariable workspaceId: String,
        @PathVariable viewId: String
    ): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        val createdBy = jdbc.query(
            "SELECT created_by FROM saved_views WHERE id = ? AND workspace_id = ?",
            { rs, _ -> rs.getObject("created_by", UUID::class.java).toString() },
            viewId,
            UUID.fromString(workspaceId)
        ).firstOrNull() ?: return ResponseEntity.notFound().build()

        if (createdBy != uid && !store.canAdminWorkspace(uid, workspaceId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Удалить представление может только автор или администратор."))
        }
        jdbc.update("DELETE FROM saved_views WHERE id = ? AND workspace_id = ?", viewId, UUID.fromString(workspaceId))
        return ResponseEntity.ok(mapOf("ok" to true))
    }
}
