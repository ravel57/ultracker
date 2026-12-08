package ru.ravel.ultracker.access.api

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import ru.ravel.ultracker.access.security.CurrentUserService
import ru.ravel.ultracker.access.service.AccessService
import ru.ravel.ultracker.common.BadRequestException
import ru.ravel.ultracker.web.UiMissingField
import ru.ravel.ultracker.web.IssueCreationRetries
import ru.ravel.ultracker.web.UiWorkspaceStore
import java.net.URI
import java.time.LocalDate
import java.util.UUID

data class CreateIssueRequest(
    val projectId: UUID,
    @field:NotBlank @field:Size(max = 500) val title: String,
    val description: String = "",
    val typeId: String? = null,
    val priorityId: String? = null,
    val assigneeId: UUID? = null,
    val requesterId: UUID? = null,
    val dueDate: LocalDate? = null,
    val tags: List<String> = emptyList(),
    val parentId: String? = null,
    val customFields: Map<String, Any?> = emptyMap()
)

data class IssueCreationError(val message: String?, val missingFields: List<UiMissingField>)

@RestController
class IssueCreateEndpoint(
    private val currentUser: CurrentUserService,
    private val access: AccessService,
    private val store: UiWorkspaceStore,
    private val retries: IssueCreationRetries,
    private val reads: ru.ravel.ultracker.access.service.IssueReadService
) {
    @Operation(summary = "Создать задачу в проекте", tags = ["Public Issues v1"])
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "201", description = "Задача создана", content = [Content(schema = Schema(implementation = IssueDto::class))])
    @ApiResponse(responseCode = "400", description = "Данные задачи отклонены")
    @ApiResponse(responseCode = "401", description = "Требуется действующий Bearer-токен с правом issues:write")
    @ApiResponse(responseCode = "403", description = "Требуется право редактирования проекта")
    @ApiResponse(responseCode = "404", description = "Проект недоступен")
    @ApiResponse(responseCode = "422", description = "Не заполнены обязательные поля", content = [Content(schema = Schema(implementation = IssueCreationError::class))])
    @ApiResponse(responseCode = "200", description = "Повтор запроса с тем же ключом и данными", useReturnTypeSchema = false, content = [Content(schema = Schema(implementation = IssueDto::class))])
    @ApiResponse(responseCode = "409", description = "Конфликт ключа идемпотентности")
    @PostMapping(ISSUE_LIST_PATH)
    fun createIssue(@Valid @RequestBody body: CreateIssueRequest, @RequestHeader("Idempotency-Key", required = false) key: String?): ResponseEntity<Any> {
        val principal = currentUser.requireCurrentPrincipal()
        return synchronized(store) {
            val project = access.requireProjectWrite(principal, body.projectId)
            if (body.requesterId != null && !access.canAssignUserToProject(body.requesterId, project)) {
                throw BadRequestException("У инициатора должен быть доступ к проекту.")
            }
            val result = store.createIssue(
                actorId = principal.user.id.toString(),
                source = "REST API",
                projectId = project.id.toString(),
                title = body.title,
                description = body.description,
                typeId = body.typeId,
                priorityId = body.priorityId,
                assigneeId = body.assigneeId?.toString(),
                requesterId = body.requesterId?.toString(),
                dueDate = body.dueDate?.toString(),
                tags = body.tags,
                parentId = body.parentId,
                customFields = body.customFields,
                integrationId = principal.integrationId ?: "OIDC",
                retry = retries.request(key, body)
            )
            val issue = result.data
            if (issue == null) {
                if (result.missingFields.isEmpty()) throw BadRequestException(result.error ?: "Не удалось создать задачу.")
                return@synchronized ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT)
                    .body(IssueCreationError(result.error, result.missingFields))
            }
            val location = URI.create("$ISSUE_LIST_PATH/${issue.id}")
            val response = if (result.replayed) ResponseEntity.ok().location(location).header("Idempotency-Replayed", "true")
            else ResponseEntity.created(location)
            response.body(reads.get(principal, issue.id))
        }
    }
}
