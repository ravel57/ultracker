package ru.ravel.ultracker.access.api

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.parameters.RequestBody as OpenApiRequestBody
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import ru.ravel.ultracker.access.security.AuthenticatedPrincipal
import ru.ravel.ultracker.access.security.CurrentUserService
import ru.ravel.ultracker.access.service.IssueReadService
import ru.ravel.ultracker.access.service.restChange
import ru.ravel.ultracker.common.BadRequestException
import ru.ravel.ultracker.common.NotFoundException
import ru.ravel.ultracker.web.UiActionResult
import ru.ravel.ultracker.web.UiComment
import ru.ravel.ultracker.web.UiIssueLink
import ru.ravel.ultracker.web.UiWorkspaceStore
import java.time.LocalDate

internal const val ISSUE_ARCHIVE_PATH = "/api/v1/issues/{issueId}/archive"
internal const val ISSUE_COMMENTS_PATH = "/api/v1/issues/{issueId}/comments"
internal const val ISSUE_COMMENT_PATH = "/api/v1/issues/{issueId}/comments/{commentId}"
internal const val ISSUE_LINKS_PATH = "/api/v1/issues/{issueId}/links"
internal const val ISSUE_LINK_PATH = "/api/v1/issues/{issueId}/links/{linkId}"

data class EditIssueFields(
    val title: String?,
    val description: String?,
    val typeId: String?,
    val statusId: String?,
    val priorityId: String?,
    val assigneeId: String?,
    val requesterId: String?,
    val dueDate: LocalDate?,
    val parentId: String?,
    val tags: List<String>?,
    val archived: Boolean?,
    val customFields: Map<String, Any?>?
)

data class ArchiveIssueRequest(val archived: Boolean)
data class IssueCommentRequest(val text: String, val replyToId: String? = null)
data class EditIssueCommentRequest(val text: String)
data class IssueLinkRequest(val targetIssueId: String, val linkTypeId: String)

@Tag(name = "Public Issues v1")
@SecurityRequirement(name = "bearerAuth")
@RestController
class IssueMutationEndpoints(
    private val currentUser: CurrentUserService,
    private val reads: IssueReadService,
    private val store: UiWorkspaceStore
) {
    private val textFields = setOf("title", "description", "typeId", "statusId", "priorityId", "assigneeId", "requesterId", "dueDate", "parentId")
    private val clearable = setOf("assigneeId", "dueDate", "parentId")

    @Operation(summary = "Изменить поля задачи")
    @OpenApiRequestBody(required = true, content = [Content(schema = Schema(implementation = EditIssueFields::class))])
    @PatchMapping(ISSUE_DETAIL_PATH)
    fun update(@PathVariable issueId: String, @RequestBody body: Map<String, Any?>): ResponseEntity<Any> {
        val fields = mutableMapOf<String, Any?>()
        var custom: Map<String, Any?> = emptyMap()
        for ((key, value) in body) {
            when {
                key in textFields && (value is String || (value == null && key in clearable)) -> fields[key] = value
                key == "archived" && value is Boolean -> fields[key] = value
                key == "tags" && value is List<*> && value.all { it is String } -> fields[key] = value
                key == "customFields" && value is Map<*, *> -> custom = value.entries.associate { it.key.toString() to it.value }
                else -> throw BadRequestException("Недопустимое поле или значение: $key.")
            }
        }
        if ((fields["title"] as? String)?.length?.let { it > 500 } == true) {
            throw BadRequestException("Заголовок не должен превышать 500 символов.")
        }
        return mutateIssue(issueId, fields, custom)
    }

    @Operation(summary = "Архивировать или восстановить задачу")
    @PatchMapping(ISSUE_ARCHIVE_PATH)
    fun archive(@PathVariable issueId: String, @RequestBody body: ArchiveIssueRequest): ResponseEntity<Any> =
        mutateIssue(issueId, mapOf("archived" to body.archived))

    private fun mutateIssue(issueId: String, fields: Map<String, Any?>, custom: Map<String, Any?> = emptyMap()): ResponseEntity<Any> =
        write(issueId) { principal ->
            val issue = reads.get(principal, issueId)
            if ((fields.isEmpty() && custom.isEmpty()) ||
                (custom.isEmpty() && fields.size == 1 && fields["archived"] == issue.archived)) {
                return@write ResponseEntity.ok(issue)
            }
            val result = store.updateIssue(principal.user.id.toString(), "REST API", issueId, fields, custom, principal.integrationId ?: "OIDC")
            if (result.ok) ResponseEntity.ok(reads.get(principal, issueId))
            else ResponseEntity.status(if (result.missingFields.isEmpty()) HttpStatus.BAD_REQUEST else HttpStatus.UNPROCESSABLE_CONTENT)
                .body(IssueTransitionError(result.error, result.missingFields))
        }

    @Operation(summary = "Получить комментарии задачи")
    @GetMapping(ISSUE_COMMENTS_PATH)
    fun comments(@PathVariable issueId: String): List<UiComment> = synchronized(store) {
        reads.get(currentUser.requireCurrentPrincipal(), issueId)
        requireIssue(issueId).comments.toList()
    }

    @Operation(summary = "Добавить комментарий")
    @ResponseStatus(HttpStatus.CREATED)
    @PostMapping(ISSUE_COMMENTS_PATH)
    fun addComment(@PathVariable issueId: String, @RequestBody body: IssueCommentRequest): UiComment =
        write(issueId) { principal ->
            checkAction(store.addComment(principal.user.id.toString(), issueId, body.text, body.replyToId,
                principal.restChange("add_comment", "issue", issueId)))
            requireIssue(issueId).comments.last()
        }

    @Operation(summary = "Редактировать комментарий")
    @PatchMapping(ISSUE_COMMENT_PATH)
    fun editComment(@PathVariable issueId: String, @PathVariable commentId: String, @RequestBody body: EditIssueCommentRequest): UiComment =
        write(issueId) { principal ->
            val result = store.editComment(principal.user.id.toString(), issueId, commentId, body.text,
                principal.restChange("edit_comment", "comment", commentId))
            checkAction(result)
            requireNotNull(result.data)
        }

    @Operation(summary = "Удалить комментарий")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping(ISSUE_COMMENT_PATH)
    fun deleteComment(@PathVariable issueId: String, @PathVariable commentId: String) {
        write(issueId) { principal ->
            checkAction(store.deleteComment(principal.user.id.toString(), issueId, commentId, principal.restChange("delete_comment", "comment", commentId)))
        }
    }

    @Operation(summary = "Получить видимые связи задачи")
    @GetMapping(ISSUE_LINKS_PATH)
    fun links(@PathVariable issueId: String): List<UiIssueLink> = synchronized(store) {
        val principal = currentUser.requireCurrentPrincipal()
        reads.get(principal, issueId)
        store.links.filter { link ->
            val other = when (issueId) {
                link.sourceIssueId -> link.targetIssueId
                link.targetIssueId -> link.sourceIssueId
                else -> return@filter false
            }
            try { reads.get(principal, other); true } catch (_: NotFoundException) { false }
        }
    }

    @Operation(summary = "Связать две задачи")
    @ResponseStatus(HttpStatus.CREATED)
    @PostMapping(ISSUE_LINKS_PATH)
    fun link(@PathVariable issueId: String, @RequestBody body: IssueLinkRequest): UiIssueLink =
        write(issueId) { principal ->
            reads.get(principal, body.targetIssueId)
            val result = store.createLink(principal.user.id.toString(), "REST API", issueId, body.targetIssueId, body.linkTypeId,
                principal.restChange("create_link", "issue", issueId))
            checkAction(result)
            requireNotNull(result.data)
        }

    @Operation(summary = "Удалить исходящую связь")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping(ISSUE_LINK_PATH)
    fun unlink(@PathVariable issueId: String, @PathVariable linkId: String) {
        write(issueId) { principal ->
            val link = store.links.find { it.id == linkId && it.sourceIssueId == issueId }
                ?: throw NotFoundException("Связь не найдена.")
            reads.get(principal, link.targetIssueId)
            checkAction(store.deleteVisibleLink(principal.user.id.toString(), linkId, principal.allowedWorkspaceIds?.map { it.toString() }?.toSet(),
                principal.restChange("delete_link", "link", linkId)))
        }
    }

    private fun requireIssue(id: String) = store.getIssueById(id) ?: throw NotFoundException("Задача не найдена.")

    private fun <T> write(issueId: String, action: (AuthenticatedPrincipal) -> T): T = synchronized(store) {
        val principal = currentUser.requireCurrentPrincipal()
        reads.requireWrite(principal, issueId)
        action(principal)
    }

    private fun checkAction(result: UiActionResult<*>) {
        if (!result.ok) throw BadRequestException(result.error ?: "Изменение не сохранено.")
    }
}
