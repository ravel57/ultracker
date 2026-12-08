package ru.ravel.ultracker.access.api

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import ru.ravel.ultracker.access.security.CurrentUserService
import ru.ravel.ultracker.access.service.IssueReadService
import ru.ravel.ultracker.common.NotFoundException
import ru.ravel.ultracker.web.UiMissingField
import ru.ravel.ultracker.web.UiWorkspaceStore

internal const val ISSUE_STATUS_PATH = "/api/v1/issues/{issueId}/status"

data class ChangeIssueStatusRequest(
    @field:NotBlank val statusId: String,
    val assigneeId: String? = null,
    val dueDate: java.time.LocalDate? = null,
    val description: String? = null,
    val customFields: Map<String, Any?> = emptyMap()
)

data class IssueTransitionError(val message: String?, val missingFields: List<UiMissingField>)

@RestController
class IssueStatusEndpoint(
    private val currentUser: CurrentUserService,
    private val issues: IssueReadService,
    private val store: UiWorkspaceStore
) {
    @Operation(summary = "Сменить статус задачи по правилам workflow", tags = ["Public Issues v1"])
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "200", description = "Задача обновлена", content = [Content(schema = Schema(implementation = IssueDto::class))])
    @ApiResponse(responseCode = "400", description = "Неверные данные или переход запрещён", content = [Content(schema = Schema(implementation = IssueTransitionError::class))])
    @ApiResponse(responseCode = "401", description = "Требуется Bearer-токен с правом issues:write")
    @ApiResponse(responseCode = "403", description = "Требуется право редактирования проекта")
    @ApiResponse(responseCode = "404", description = "Задача недоступна")
    @ApiResponse(responseCode = "422", description = "Требуются поля перехода", content = [Content(schema = Schema(implementation = IssueTransitionError::class))])
    @PatchMapping(ISSUE_STATUS_PATH)
    fun changeStatus(
        @PathVariable issueId: String,
        @Valid @RequestBody body: ChangeIssueStatusRequest
    ): ResponseEntity<Any> {
        val principal = currentUser.requireCurrentPrincipal()
        return synchronized(store) {
            issues.requireWrite(principal, issueId)
            val issue = store.getIssueById(issueId) ?: throw NotFoundException("Issue not found")
            if (issue.statusId == body.statusId && body.assigneeId == null && body.dueDate == null && body.description == null && body.customFields.isEmpty()) {
                return@synchronized ResponseEntity.ok(issues.get(principal, issueId))
            }
            val patch = buildMap {
                put("statusId", body.statusId)
                body.assigneeId?.let { put("assigneeId", it) }
                body.dueDate?.let { put("dueDate", it.toString()) }
                body.description?.let { put("description", it) }
            }
            val result = store.updateIssue(
                principal.user.id.toString(), "REST API", issueId, patch, body.customFields,
                integrationId = principal.integrationId ?: "OIDC", auditAction = "transition_issue"
            )
            if (result.ok) {
                ResponseEntity.ok(issues.get(principal, issueId))
            } else {
                val status = if (result.missingFields.isEmpty()) HttpStatus.BAD_REQUEST else HttpStatus.UNPROCESSABLE_CONTENT
                ResponseEntity.status(status).body(IssueTransitionError(result.error, result.missingFields))
            }
        }
    }
}
