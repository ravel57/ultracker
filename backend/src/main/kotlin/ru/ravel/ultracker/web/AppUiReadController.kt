package ru.ravel.ultracker.web

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.http.MediaType
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import ru.ravel.ultracker.access.security.UltrackerUserPrincipal
import ru.ravel.ultracker.common.ApiErrorResponse
import ru.ravel.ultracker.common.BadRequestException
import ru.ravel.ultracker.common.ForbiddenException
import ru.ravel.ultracker.common.NotFoundException
import java.util.UUID

data class UiIssuePage(
    val items: List<UiIssue>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int
)

@SecurityRequirement(name = "sessionCookie")
@ApiResponse(responseCode = "200", description = "Данные для чтения", useReturnTypeSchema = true)
@ApiResponse(
    responseCode = "401", description = "Требуется вход в систему",
    content = [Content(schema = Schema(implementation = UiErrorResponse::class))]
)
@RestController
@RequestMapping("/api/ui", produces = [MediaType.APPLICATION_JSON_VALUE])
class AppUiReadController(
    private val store: UiWorkspaceStore,
    private val search: IssueSearch
) {
    @Operation(summary = "Получить доступные пространства", tags = ["Сессия и пространства"])
    @GetMapping("/workspaces")
    fun listWorkspaces(): List<UiWorkspace> = store.accessibleWorkspaces(actorId())

    @Operation(summary = "Получить пространство", tags = ["Сессия и пространства"])
    @ReadNotFound
    @GetMapping("/workspaces/{workspaceId}")
    fun getWorkspace(@PathVariable workspaceId: String): UiWorkspace = requireWorkspace(actorId(), workspaceId)

    @Operation(summary = "Получить участников пространства", tags = ["Учётные записи и доступ"])
    @ReadNotFound
    @GetMapping("/workspaces/{workspaceId}/members")
    fun listWorkspaceMembers(@PathVariable workspaceId: String): List<UiWorkspaceMember> =
        requireWorkspace(actorId(), workspaceId).members

    @Operation(summary = "Получить шаблоны проектов пространства", tags = ["Сессия и пространства"])
    @ReadNotFound
    @GetMapping("/workspaces/{workspaceId}/templates")
    fun listWorkspaceTemplates(@PathVariable workspaceId: String): List<UiProjectTemplate> =
        requireWorkspace(actorId(), workspaceId).templates

    @Operation(
        summary = "Получить интеграционные токены пространства",
        description = "Значение каждого токена доступно его владельцу.",
        tags = ["Токены"]
    )
    @ReadNotFound
    @GetMapping("/workspaces/{workspaceId}/tokens")
    fun listWorkspaceTokens(@PathVariable workspaceId: String): List<UiToken> {
        val userId = actorId()
        requireWorkspace(userId, workspaceId)
        return store.visibleTokens(userId, workspaceId)
    }

    @Operation(summary = "Получить доступные проекты пространства", tags = ["Проекты"])
    @ReadNotFound
    @GetMapping("/workspaces/{workspaceId}/projects")
    fun listWorkspaceProjects(@PathVariable workspaceId: String): List<UiProject> {
        val userId = actorId()
        requireWorkspace(userId, workspaceId)
        return store.accessibleProjects(userId, workspaceId)
    }

    @Operation(summary = "Получить проект и его настройки", tags = ["Проекты"])
    @ReadNotFound
    @GetMapping("/projects/{projectId}")
    fun getProject(@PathVariable projectId: String): UiProject = requireProject(actorId(), projectId)

    @Operation(summary = "Получить участников проекта с явно назначенной ролью", tags = ["Учётные записи и доступ"])
    @ReadNotFound
    @GetMapping("/projects/{projectId}/members")
    fun listProjectMembers(@PathVariable projectId: String): List<UiProjectMember> = getProject(projectId).members

    @Operation(summary = "Получить пользовательские поля проекта", tags = ["Настройки проектов"])
    @ReadNotFound
    @GetMapping("/projects/{projectId}/fields")
    fun listProjectFields(@PathVariable projectId: String): List<UiCustomField> = getProject(projectId).customFields

    @Operation(summary = "Получить статусы проекта", tags = ["Настройки проектов"])
    @ReadNotFound
    @GetMapping("/projects/{projectId}/statuses")
    fun listProjectStatuses(@PathVariable projectId: String): List<UiStatus> = getProject(projectId).statuses

    @Operation(summary = "Получить типы задач проекта", tags = ["Настройки проектов"])
    @ReadNotFound
    @GetMapping("/projects/{projectId}/types")
    fun listProjectIssueTypes(@PathVariable projectId: String): List<UiIssueType> = getProject(projectId).issueTypes

    @Operation(summary = "Получить приоритеты проекта", tags = ["Настройки проектов"])
    @ReadNotFound
    @GetMapping("/projects/{projectId}/priorities")
    fun listProjectPriorities(@PathVariable projectId: String): List<UiPriority> = getProject(projectId).priorities

    @Operation(summary = "Получить типы связей проекта", tags = ["Настройки проектов"])
    @ReadNotFound
    @GetMapping("/projects/{projectId}/link-types")
    fun listProjectLinkTypes(@PathVariable projectId: String): List<UiLinkType> = getProject(projectId).linkTypes

    @Operation(summary = "Получить учётные записи участников пространства", tags = ["Учётные записи и доступ"])
    @ReadNotFound
    @ApiResponse(
        responseCode = "403", description = "Требуются права администратора пространства",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))]
    )
    @GetMapping("/accounts")
    fun listAccounts(@RequestParam workspaceId: String): List<UiUser> {
        val userId = actorId()
        val workspace = requireWorkspace(userId, workspaceId)
        if (!store.canAdminWorkspace(userId, workspaceId)) {
            throw ForbiddenException("Требуются права администратора пространства.")
        }
        return workspace.members.mapNotNull { store.getUser(it.userId) }
    }

    @Operation(summary = "Найти задачи по тексту и фильтрам", tags = ["Задачи"])
    @ReadNotFound
    @ApiResponse(
        responseCode = "400", description = "Неверные параметры пагинации",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))]
    )
    @GetMapping("/issues")
    fun searchIssues(
        @RequestParam(required = false) workspaceId: String?,
        @RequestParam(required = false) projectId: String?,
        @Parameter(description = "Поиск по ключу, заголовку, описанию или тегам")
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) statusId: String?,
        @RequestParam(required = false) priorityId: String?,
        @Parameter(description = "Идентификатор исполнителя или __none для задач без исполнителя")
        @RequestParam(required = false) assigneeId: String?,
        @RequestParam(required = false) typeId: String?,
        @RequestParam(required = false) tag: String?,
        @RequestParam(defaultValue = "false") archivedOnly: Boolean,
        @RequestParam(required = false) fieldId: String?,
        @Parameter(description = "Оператор пользовательского поля", schema = Schema(allowableValues = ["eq", "contains", "lt", "lte", "gt", "gte"]))
        @RequestParam(required = false) fieldOperator: String?,
        @RequestParam(required = false) fieldValue: String?,
        @RequestParam(defaultValue = "false") includeArchived: Boolean,
        @Parameter(description = "Номер страницы с нуля", schema = Schema(minimum = "0"))
        @RequestParam(defaultValue = "0") page: Int,
        @Parameter(schema = Schema(minimum = "1", maximum = "100"))
        @RequestParam(defaultValue = "50") size: Int
    ): UiIssuePage = synchronized(store) {
        if (page < 0 || size !in 1..100) throw BadRequestException("Неверные параметры пагинации.")
        val userId = actorId()
        workspaceId?.let { requireWorkspace(userId, it) }
        val projectIds = if (projectId != null) {
            val project = requireProject(userId, projectId)
            if (workspaceId != null && project.workspaceId != workspaceId) throw NotFoundException("Проект не найден.")
            setOf(project.id)
        } else {
            store.projects.asSequence()
                .filter { (workspaceId == null || it.workspaceId == workspaceId) && store.canAccessProject(userId, it.id) }
                .map { it.id }
                .toSet()
        }
        val fieldFilter = CustomFieldFilter.fromParameters(fieldId, fieldOperator, fieldValue)
        val criteria = IssueSearchCriteria(q, statusId, priorityId, typeId, assigneeId, includeArchived, fieldFilter, tag, archivedOnly)
        val results = search.find(projectIds.map(UUID::fromString), criteria, page.toLong() * size, size)
        val visible = store.issues.associateBy { it.id }
        val items = results.ids.mapNotNull { visible[it]?.let { issue -> withVisibleHistory(userId, issue) } }
        UiIssuePage(items, page, size, results.total, results.totalPages(size))
    }

    @Operation(summary = "Получить карточку задачи по идентификатору", tags = ["Задачи"])
    @ReadNotFound
    @GetMapping("/issues/{issueId}")
    fun getIssue(@PathVariable issueId: String): UiIssue {
        val userId = actorId()
        return withVisibleHistory(userId, requireIssue(userId, issueId))
    }

    @Operation(summary = "Получить комментарии задачи", tags = ["Задачи"])
    @ReadNotFound
    @GetMapping("/issues/{issueId}/comments")
    fun listIssueComments(@PathVariable issueId: String): List<UiComment> = requireIssue(actorId(), issueId).comments

    @Operation(summary = "Получить историю изменений задачи", tags = ["Задачи"])
    @ReadNotFound
    @GetMapping("/issues/{issueId}/history")
    fun listIssueHistory(@PathVariable issueId: String): List<UiHistoryEntry> = getIssue(issueId).history

    @Operation(summary = "Получить связи задачи с доступными задачами", tags = ["Задачи"])
    @ReadNotFound
    @GetMapping("/issues/{issueId}/links")
    fun listIssueLinks(@PathVariable issueId: String): List<UiIssueLink> {
        val userId = actorId()
        requireIssue(userId, issueId)
        return store.links.filter { link ->
            val otherId = when (issueId) {
                link.sourceIssueId -> link.targetIssueId
                link.targetIssueId -> link.sourceIssueId
                else -> return@filter false
            }
            canReadIssue(userId, otherId)
        }
    }

    @Operation(summary = "Получить доступные доски", tags = ["Доски"])
    @ReadNotFound
    @GetMapping("/boards")
    fun listBoards(@RequestParam(required = false) projectId: String?): List<UiBoard> {
        val userId = actorId()
        if (projectId != null) return store.projectBoards(requireProject(userId, projectId).id)
        return store.boards.filter { store.canAccessProject(userId, it.projectId) }
    }

    @Operation(summary = "Получить доску", tags = ["Доски"])
    @ReadNotFound
    @GetMapping("/boards/{boardId}")
    fun getBoard(@PathVariable boardId: String): UiBoard =
        store.boards.find { it.id == boardId && store.canAccessProject(actorId(), it.projectId) }
            ?: throw NotFoundException("Доска не найдена.")

    @Operation(summary = "Получить доступные холсты", tags = ["Холсты"])
    @ReadNotFound
    @GetMapping("/canvases")
    fun listCanvases(@RequestParam(required = false) projectId: String?): List<UiCanvas> {
        val userId = actorId()
        val canvases = if (projectId != null) store.projectCanvases(requireProject(userId, projectId).id)
            else store.canvases.filter { store.canAccessProject(userId, it.projectId) }
        return canvases.map { canvas -> canvas.withVisibleTasks { canReadIssue(userId, it) } }
    }

    @Operation(summary = "Получить холст с элементами и стрелками", tags = ["Холсты"])
    @ReadNotFound
    @GetMapping("/canvases/{canvasId}")
    fun getCanvas(@PathVariable canvasId: String): UiCanvas {
        val userId = actorId()
        val canvas = store.canvases.find { it.id == canvasId && store.canAccessProject(userId, it.projectId) }
            ?: throw NotFoundException("Холст не найден.")
        return canvas.withVisibleTasks { canReadIssue(userId, it) }
    }

    @Operation(summary = "Получить уведомления текущего пользователя", tags = ["Уведомления"])
    @GetMapping("/notifications")
    fun listNotifications(): List<UiNotificationView> = store.visibleNotifications(actorId())

    private fun actorId(): String =
        (SecurityContextHolder.getContext().authentication?.principal as? UltrackerUserPrincipal)?.userId
            ?: throw ForbiddenException("Требуется веб-сессия.")

    private fun requireWorkspace(userId: String, workspaceId: String): UiWorkspace =
        store.getWorkspace(workspaceId)?.takeIf { ws -> ws.members.any { it.userId == userId } }
            ?: throw NotFoundException("Пространство не найдено.")

    private fun requireProject(userId: String, projectId: String): UiProject =
        store.getProject(projectId)?.takeIf { store.canAccessProject(userId, projectId) }
            ?: throw NotFoundException("Проект не найден.")

    private fun requireIssue(userId: String, issueId: String): UiIssue =
        store.getIssueById(issueId)?.takeIf { store.canAccessProject(userId, it.projectId) }
            ?: throw NotFoundException("Задача не найдена.")

    private fun canReadIssue(userId: String, issueId: String): Boolean =
        store.getIssueById(issueId)?.let { store.canAccessProject(userId, it.projectId) } == true

    private fun withVisibleHistory(userId: String, issue: UiIssue): UiIssue =
        issue.withVisibleHistory { canReadIssue(userId, it) }
}

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@ApiResponse(
    responseCode = "404", description = "Объект не найден или недоступен",
    content = [Content(schema = Schema(implementation = ApiErrorResponse::class))]
)
private annotation class ReadNotFound
