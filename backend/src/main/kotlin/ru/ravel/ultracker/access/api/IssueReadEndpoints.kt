package ru.ravel.ultracker.access.api

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import ru.ravel.ultracker.access.security.CurrentUserService
import ru.ravel.ultracker.access.service.IssueReadService
import ru.ravel.ultracker.web.CustomFieldFilter
import ru.ravel.ultracker.web.IssueSearchCriteria
import java.util.UUID

internal const val ISSUE_LIST_PATH = "/api/v1/issues"
internal const val ISSUE_DETAIL_PATH = "/api/v1/issues/{issueId}"

@Tag(name = "Public Issues v1", description = "Чтение задач из доступных проектов")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "401", description = "Требуется действующий Bearer-токен")
@RestController
class IssueReadEndpoints(
    private val currentUser: CurrentUserService,
    private val issues: IssueReadService
) {
    @Operation(summary = "Получить список задач")
    @ApiResponse(responseCode = "200", description = "Страница задач", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Недопустимый параметр запроса")
    @ApiResponse(responseCode = "404", description = "Пространство или проект недоступны")
    @GetMapping(ISSUE_LIST_PATH)
    fun listIssues(
        @RequestParam(required = false) workspaceId: UUID?,
        @RequestParam(required = false) projectId: UUID?,
        @Parameter(description = "Идентификатор статуса", example = "st-todo")
        @RequestParam(required = false) statusId: String?,
        @Parameter(description = "Поиск по ключу, заголовку, описанию или тегам")
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) typeId: String?,
        @RequestParam(required = false) priorityId: String?,
        @RequestParam(required = false) assigneeId: String?,
        @RequestParam(required = false) tag: String?,
        @RequestParam(defaultValue = "false") archivedOnly: Boolean,
        @RequestParam(required = false) fieldId: String?,
        @Parameter(description = "Оператор пользовательского поля", schema = Schema(allowableValues = ["eq", "contains", "lt", "lte", "gt", "gte"]))
        @RequestParam(required = false) fieldOperator: String?,
        @RequestParam(required = false) fieldValue: String?,
        @Parameter(description = "Включить архивные задачи")
        @RequestParam(defaultValue = "false") includeArchived: Boolean,
        @Parameter(description = "Номер страницы с нуля", schema = Schema(minimum = "0"))
        @RequestParam(defaultValue = "0") page: Int,
        @Parameter(schema = Schema(minimum = "1", maximum = "100"))
        @RequestParam(defaultValue = "50") size: Int
    ): IssuePage = issues.list(
        currentUser.requireCurrentPrincipal(), workspaceId, projectId,
        IssueSearchCriteria(q, statusId, priorityId, typeId, assigneeId, includeArchived, CustomFieldFilter.fromParameters(fieldId, fieldOperator, fieldValue), tag, archivedOnly),
        page, size
    )

    @Operation(summary = "Получить задачу по идентификатору")
    @ApiResponse(responseCode = "200", description = "Задача", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "404", description = "Задача недоступна")
    @GetMapping(ISSUE_DETAIL_PATH)
    fun getIssue(@PathVariable issueId: String): IssueDto =
        issues.get(currentUser.requireCurrentPrincipal(), issueId)
}

data class IssuePage(val items: List<IssueDto>, val page: Int, val size: Int, val totalElements: Long, val totalPages: Int)

data class IssueDto(
    val id: String,
    val key: String,
    val projectId: UUID,
    val workspaceId: UUID,
    val title: String,
    val description: String,
    val typeId: String,
    val statusId: String,
    val priorityId: String,
    val requesterId: String,
    val authorId: String,
    val assigneeId: String?,
    val dueDate: String?,
    val parentId: String?,
    val archived: Boolean,
    val createdAt: String,
    val updatedAt: String,
    val tags: List<String> = emptyList(),
    val customFields: Map<String, Any?> = emptyMap()
)
