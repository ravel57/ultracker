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

data class IssueTemplateChecklistDto(
    val title: String = "",
    val items: List<String> = emptyList()
)

data class IssueTemplateDto(
    val id: String,
    val projectId: String,
    val name: String,
    val typeId: String? = null,
    val priorityId: String? = null,
    val titleTemplate: String = "",
    val descriptionTemplate: String = "",
    val tags: List<String> = emptyList(),
    val checklists: List<IssueTemplateChecklistDto> = emptyList(),
    val createdAt: String
)

data class UpsertIssueTemplateBody(
    val name: String = "",
    val typeId: String? = null,
    val priorityId: String? = null,
    val titleTemplate: String = "",
    val descriptionTemplate: String = "",
    val tags: List<String> = emptyList(),
    val checklists: List<IssueTemplateChecklistDto> = emptyList()
)

@Tag(name = "UI Issue Templates", description = "Шаблоны карточек задач и чек-листов проекта")
@SecurityRequirement(name = "sessionCookie")
@RestController
@RequestMapping("/api/ui")
class IssueTemplateController(
    private val store: UiWorkspaceStore,
    private val jdbc: JdbcTemplate,
    private val objectMapper: ObjectMapper
) {
    private fun actorId(): String {
        val principal = SecurityContextHolder.getContext().authentication?.principal as? UltaskerUserPrincipal
            ?: throw IllegalStateException("Unauthenticated")
        return principal.userId
    }

    @Operation(summary = "Получить шаблоны карточек проекта")
    @GetMapping("/projects/{projectId}/issue-templates")
    fun listTemplates(@PathVariable projectId: String): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        if (!store.canAccessProject(uid, projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Нет доступа к проекту."))
        }
        val rows = jdbc.query(
            """
            SELECT id, project_id, name, type_id, priority_id, title_template, description_template, tags_json, checklists_json, created_at
            FROM issue_templates
            WHERE project_id = ?
            ORDER BY created_at ASC
            """.trimIndent(),
            { rs, _ -> mapRow(rs) },
            UUID.fromString(projectId)
        )
        return ResponseEntity.ok(mapOf("ok" to true, "data" to rows))
    }

    @Operation(summary = "Создать шаблон карточки и чек-листов")
    @PostMapping("/projects/{projectId}/issue-templates")
    fun createTemplate(
        @PathVariable projectId: String,
        @RequestBody body: UpsertIssueTemplateBody
    ): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        if (!store.canAdminProject(uid, projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Требуются права администратора проекта."))
        }
        val cleanName = body.name.trim()
        if (cleanName.isBlank()) {
            return ResponseEntity.badRequest().body(mapOf("ok" to false, "error" to "Укажите название шаблона."))
        }
        val cleanTags = body.tags.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val cleanChecklists = body.checklists
            .map { cl -> IssueTemplateChecklistDto(cl.title.trim().ifBlank { "Чек-лист" }, cl.items.map { it.trim() }.filter { it.isNotBlank() }) }
            .filter { it.items.isNotEmpty() }
        val id = "itpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
        val now = Instant.now().toString()

        jdbc.update(
            """
            INSERT INTO issue_templates (id, project_id, name, type_id, priority_id, title_template, description_template, tags_json, checklists_json, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            id,
            UUID.fromString(projectId),
            cleanName.take(160),
            body.typeId?.takeIf { it.isNotBlank() },
            body.priorityId?.takeIf { it.isNotBlank() },
            body.titleTemplate.take(500),
            body.descriptionTemplate,
            objectMapper.writeValueAsString(cleanTags),
            objectMapper.writeValueAsString(cleanChecklists),
            now
        )
        val dto = IssueTemplateDto(
            id, projectId, cleanName.take(160),
            body.typeId?.takeIf { it.isNotBlank() },
            body.priorityId?.takeIf { it.isNotBlank() },
            body.titleTemplate.take(500), body.descriptionTemplate,
            cleanTags, cleanChecklists, now
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(mapOf("ok" to true, "data" to dto))
    }

    @Operation(summary = "Обновить шаблон карточки")
    @PatchMapping("/projects/{projectId}/issue-templates/{templateId}")
    fun updateTemplate(
        @PathVariable projectId: String,
        @PathVariable templateId: String,
        @RequestBody body: UpsertIssueTemplateBody
    ): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        if (!store.canAdminProject(uid, projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Требуются права администратора проекта."))
        }
        val cleanName = body.name.trim()
        if (cleanName.isBlank()) {
            return ResponseEntity.badRequest().body(mapOf("ok" to false, "error" to "Укажите название шаблона."))
        }
        val cleanTags = body.tags.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val cleanChecklists = body.checklists
            .map { cl -> IssueTemplateChecklistDto(cl.title.trim().ifBlank { "Чек-лист" }, cl.items.map { it.trim() }.filter { it.isNotBlank() }) }
            .filter { it.items.isNotEmpty() }

        val updated = jdbc.update(
            """
            UPDATE issue_templates
            SET name = ?, type_id = ?, priority_id = ?, title_template = ?, description_template = ?, tags_json = ?, checklists_json = ?
            WHERE id = ? AND project_id = ?
            """.trimIndent(),
            cleanName.take(160),
            body.typeId?.takeIf { it.isNotBlank() },
            body.priorityId?.takeIf { it.isNotBlank() },
            body.titleTemplate.take(500),
            body.descriptionTemplate,
            objectMapper.writeValueAsString(cleanTags),
            objectMapper.writeValueAsString(cleanChecklists),
            templateId,
            UUID.fromString(projectId)
        )
        if (updated == 0) return ResponseEntity.notFound().build()
        val row = jdbc.query(
            """
            SELECT id, project_id, name, type_id, priority_id, title_template, description_template, tags_json, checklists_json, created_at
            FROM issue_templates WHERE id = ? AND project_id = ?
            """.trimIndent(),
            { rs, _ -> mapRow(rs) },
            templateId,
            UUID.fromString(projectId)
        ).first()
        return ResponseEntity.ok(mapOf("ok" to true, "data" to row))
    }

    @Operation(summary = "Удалить шаблон карточки")
    @DeleteMapping("/projects/{projectId}/issue-templates/{templateId}")
    fun deleteTemplate(
        @PathVariable projectId: String,
        @PathVariable templateId: String
    ): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        if (!store.canAdminProject(uid, projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Требуются права администратора проекта."))
        }
        val deleted = jdbc.update(
            "DELETE FROM issue_templates WHERE id = ? AND project_id = ?",
            templateId,
            UUID.fromString(projectId)
        )
        if (deleted == 0) return ResponseEntity.notFound().build()
        return ResponseEntity.ok(mapOf("ok" to true))
    }

    private fun mapRow(rs: java.sql.ResultSet): IssueTemplateDto {
        val tagsNode = runCatching { objectMapper.readTree(rs.getString("tags_json")) }.getOrNull()
        val tags: List<String> = if (tagsNode != null && tagsNode.isArray) {
            (0 until tagsNode.size()).map { i -> tagsNode.get(i).asString("") }
        } else emptyList()
        val clNode = runCatching { objectMapper.readTree(rs.getString("checklists_json")) }.getOrNull()
        val checklists: List<IssueTemplateChecklistDto> = if (clNode != null && clNode.isArray) {
            (0 until clNode.size()).map { i ->
                val entry = clNode.get(i)
                val itemsNode = entry.path("items")
                val items: List<String> = if (itemsNode.isArray) {
                    (0 until itemsNode.size()).map { j -> itemsNode.get(j).asString("") }
                } else emptyList()
                IssueTemplateChecklistDto(entry.path("title").asString(""), items)
            }
        } else emptyList()
        return IssueTemplateDto(
            id = rs.getString("id"),
            projectId = rs.getObject("project_id", UUID::class.java).toString(),
            name = rs.getString("name"),
            typeId = rs.getString("type_id"),
            priorityId = rs.getString("priority_id"),
            titleTemplate = rs.getString("title_template").orEmpty(),
            descriptionTemplate = rs.getString("description_template").orEmpty(),
            tags = tags,
            checklists = checklists,
            createdAt = rs.getString("created_at")
        )
    }
}
