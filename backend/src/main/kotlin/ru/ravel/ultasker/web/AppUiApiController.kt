package ru.ravel.ultasker.web

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.parameters.RequestBody as OpenApiRequestBody
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.servlet.http.HttpSession
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.*
import ru.ravel.ultasker.access.api.ReplaceChecklistsRequest
import ru.ravel.ultasker.access.security.UltaskerUserPrincipal
import java.util.UUID

@SecurityRequirement(name = "sessionCookie")
@ApiResponse(
    responseCode = "401",
    description = "Требуется вход в систему",
    content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
)
@RestController
@RequestMapping("/api/ui")
class AppUiApiController(
    private val store: UiWorkspaceStore
) {
    private val attrWorkspaceId = "ULTASKER_WS_ID"

    private fun actorId(): String {
        val principal = SecurityContextHolder.getContext().authentication?.principal as? UltaskerUserPrincipal
            ?: throw IllegalStateException("Unauthenticated")
        return principal.userId
    }

    private fun activeWorkspaceId(session: HttpSession, uid: String): String {
        val saved = session.getAttribute(attrWorkspaceId) as? String
        val accessible = store.accessibleWorkspaces(uid)
        if (saved != null && accessible.any { it.id == saved }) return saved
        return accessible.firstOrNull()?.id.orEmpty()
    }

    private fun stringIds(value: Any?): List<String>? = value?.let {
        (it as? List<*>)?.map { id -> id as? String ?: throw ru.ravel.ultasker.common.BadRequestException("Укажите список идентификаторов.") }
            ?: throw ru.ravel.ultasker.common.BadRequestException("Укажите список идентификаторов.")
    }

    private fun activeSource(): String = "UI"

    private fun canReadIssue(userId: String, issueId: String): Boolean =
        store.getIssueById(issueId)?.let { store.canAccessProject(userId, it.projectId) } == true

    private fun snapshot(session: HttpSession): Map<String, Any?> {
        val uid = actorId()
        val wsId = activeWorkspaceId(session, uid)
        val accessibleWs = store.accessibleWorkspaces(uid)
        val visibleUserIds = accessibleWs.flatMap { it.members }.mapTo(mutableSetOf(), UiWorkspaceMember::userId)
        visibleUserIds += uid
        val accessibleProjects = store.projects.filter { store.canAccessProject(uid, it.id) }
        val accessibleProjectIds = accessibleProjects.map { it.id }.toSet()
        val accessibleIssues = store.issues.filter { it.projectId in accessibleProjectIds }
        val accessibleIssueIds = accessibleIssues.map { it.id }.toSet()
        val accessibleLinks = store.links.filter {
            it.sourceIssueId in accessibleIssueIds && it.targetIssueId in accessibleIssueIds
        }
        val accessibleBoards = store.boards.filter { it.projectId in accessibleProjectIds }
        val accessibleCanvases = store.canvases.filter { it.projectId in accessibleProjectIds }.sortedBy { it.sortOrder }
        val notifications = store.visibleNotifications(uid)
        val canAdminWs = wsId.isNotEmpty() && store.canAdminWorkspace(uid, wsId)

        return mapOf(
            "currentUser" to store.getUser(uid),
            "currentWorkspaceId" to wsId,
            "canAdminWorkspace" to canAdminWs,
            "isWorkspaceOwner" to (wsId.isNotEmpty() && store.getWorkspaceRole(uid, wsId) == "workspace_owner"),
            "users" to store.users.filter { it.id in visibleUserIds },
            "workspaces" to accessibleWs,
            "allWorkspaces" to accessibleWs,
            "projects" to accessibleProjects,
            "allProjects" to accessibleProjects,
            "issues" to accessibleIssues.map { it.withVisibleHistory(accessibleIssueIds::contains) },
            "links" to accessibleLinks,
            "boards" to accessibleBoards,
            "canvases" to accessibleCanvases.map { it.withVisibleTasks(accessibleIssueIds::contains) },
            "notifications" to notifications,
            "tokens" to store.visibleTokens(uid, wsId),
            "invitations" to store.visibleInvitations(uid, wsId)
        )
    }

    private fun <T> actionResponse(
        result: UiActionResult<T>,
        session: HttpSession,
        statusOnError: HttpStatus = HttpStatus.BAD_REQUEST
    ): ResponseEntity<Map<String, Any?>> {
        if (!result.ok) {
            val status = if (result.missingFields.isNotEmpty()) HttpStatus.UNPROCESSABLE_CONTENT else statusOnError
            return ResponseEntity.status(status).body(
                mapOf(
                    "ok" to false,
                    "error" to result.error,
                    "missingFields" to result.missingFields
                )
            )
        }
        val uid = actorId()
        val data = when (val item = result.data) {
            is UiIssue -> item.withVisibleHistory { canReadIssue(uid, it) }
            is UiCanvas -> item.withVisibleTasks { canReadIssue(uid, it) }
            else -> item
        }
        return ResponseEntity.ok(
            mapOf(
                "ok" to true,
                "data" to data,
                "replayed" to result.replayed,
                "state" to snapshot(session)
            )
        )
    }

    // --- State & Session ---
    @Operation(summary = "Получить состояние веб-приложения", tags = ["Сессия и пространства"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateResponse::class))]
    )
    @GetMapping("/state")
    fun getState(session: HttpSession): Map<String, Any?> = snapshot(session)

    @Operation(summary = "Выбрать активное пространство", tags = ["Сессия и пространства"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiSelectWorkspaceRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @PostMapping("/session/workspace")
    fun switchWorkspace(@RequestBody body: Map<String, String>, session: HttpSession): Map<String, Any?> {
        val uid = actorId()
        val wsId = body["workspaceId"]
        if (wsId != null && store.accessibleWorkspaces(uid).any { it.id == wsId }) {
            session.setAttribute(attrWorkspaceId, wsId)
        }
        return mapOf("ok" to true, "state" to snapshot(session))
    }

    @Operation(summary = "Создать пространство", tags = ["Сессия и пространства"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiNameRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiWorkspaceActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/workspaces")
    fun createWorkspace(@RequestBody body: Map<String, String>, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.createWorkspace(actorId(), body["name"].orEmpty())
        if (res.ok && res.data != null) {
            session.setAttribute(attrWorkspaceId, res.data.id)
        }
        return actionResponse(res, session)
    }

    @Operation(summary = "Переименовать пространство", tags = ["Сессия и пространства"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiNameRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiWorkspaceActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PatchMapping("/workspaces/{workspaceId}")
    fun updateWorkspace(
        @PathVariable workspaceId: String,
        @RequestBody body: Map<String, String>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.updateWorkspace(actorId(), workspaceId, body["name"].orEmpty())
        return actionResponse(res, session)
    }

    @Operation(summary = "Удалить пространство", tags = ["Сессия и пространства"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/workspaces/{workspaceId}")
    fun deleteWorkspace(
        @PathVariable workspaceId: String,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.deleteWorkspace(actorId(), workspaceId)
        if (res.ok && session.getAttribute(attrWorkspaceId) == workspaceId) {
            session.removeAttribute(attrWorkspaceId)
        }
        return actionResponse(res, session)
    }

    // --- Accounts & Access Permissions ---
    data class CreateAccountBody(
        val name: String = "",
        val handle: String = "",
        val email: String = "",
        val title: String = "",
        val password: String = "",
        val workspaceRole: String = "member"
    )

    @Operation(summary = "Создать учётную запись", tags = ["Учётные записи и доступ"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiAccountActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/accounts")
    fun createAccount(@RequestBody body: CreateAccountBody, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        val wsId = activeWorkspaceId(session, uid)
        val res = store.createUserAccount(
            actorId = uid,
            workspaceId = wsId,
            name = body.name,
            handle = body.handle,
            email = body.email,
            title = body.title,
            rawPassword = body.password,
            workspaceRole = body.workspaceRole
        )
        return actionResponse(res, session)
    }

    data class UpdateAccountBody(
        val name: String = "",
        val email: String = "",
        val title: String = "",
        val newPassword: String? = null,
        val enabled: Boolean = true
    )

    @Operation(summary = "Обновить учётную запись", tags = ["Учётные записи и доступ"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiAccountActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PutMapping("/accounts/{targetUserId}")
    fun updateAccount(
        @PathVariable targetUserId: String,
        @RequestBody body: UpdateAccountBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        val wsId = activeWorkspaceId(session, uid)
        val res = store.updateUserAccount(
            actorId = uid,
            workspaceId = wsId,
            targetUserId = targetUserId,
            name = body.name,
            email = body.email,
            title = body.title,
            newPassword = body.newPassword,
            enabled = body.enabled
        )
        return actionResponse(res, session)
    }

    @Operation(summary = "Удалить учётную запись", tags = ["Учётные записи и доступ"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/accounts/{targetUserId}")
    fun deleteAccount(
        @PathVariable targetUserId: String,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        val wsId = activeWorkspaceId(session, uid)
        val res = store.deleteUserAccount(uid, wsId, targetUserId)
        return actionResponse(res, session)
    }

    @Operation(summary = "Изменить доступ учётной записи к пространству", tags = ["Учётные записи и доступ"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiWorkspaceAccessRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PutMapping("/accounts/{targetUserId}/workspace-access")
    fun updateAccountWorkspaceAccess(
        @PathVariable targetUserId: String,
        @RequestBody body: Map<String, String>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.setUserWorkspaceAccess(
            actorId = actorId(),
            workspaceId = body["workspaceId"].orEmpty(),
            targetUserId = targetUserId,
            role = body["role"].orEmpty()
        )
        return actionResponse(res, session)
    }

    @Operation(summary = "Изменить доступ учётной записи к проекту", tags = ["Учётные записи и доступ"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiProjectAccessRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PutMapping("/accounts/{targetUserId}/project-access")
    fun updateAccountProjectAccess(
        @PathVariable targetUserId: String,
        @RequestBody body: Map<String, String>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.setUserProjectAccess(
            actorId = actorId(),
            projectId = body["projectId"].orEmpty(),
            targetUserId = targetUserId,
            role = body["role"].orEmpty()
        )
        return actionResponse(res, session)
    }

    // --- Issues ---
    data class CreateIssueBody(
        val projectId: String = "",
        val title: String = "",
        val description: String = "",
        val typeId: String? = null,
        val priorityId: String? = null,
        val assigneeId: String? = null,
        val requesterId: String? = null,
        val dueDate: String? = null,
        val tags: List<String> = emptyList(),
        val parentId: String? = null,
        val customFields: Map<String, Any?> = emptyMap(),
        val cardColor: String? = null
    )

    @Operation(summary = "Создать задачу", tags = ["Задачи"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiIssueActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(
        responseCode = "422", description = "Требуется заполнить обязательные поля",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/issues")
    fun createIssue(@RequestBody body: CreateIssueBody, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.createIssue(
            actorId = actorId(),
            source = activeSource(),
            projectId = body.projectId,
            title = body.title,
            description = body.description,
            typeId = body.typeId,
            priorityId = body.priorityId,
            assigneeId = body.assigneeId,
            requesterId = body.requesterId,
            dueDate = body.dueDate,
            tags = body.tags,
            parentId = body.parentId,
            customFields = body.customFields,
            cardColor = body.cardColor
        )
        return actionResponse(res, session)
    }

    data class UpdateIssueBody(
        @field:Schema(implementation = UiIssuePatch::class)
        val patch: Map<String, Any?> = emptyMap(),
        val customPatch: Map<String, Any?> = emptyMap()
    )

    @Operation(summary = "Обновить поля или статус задачи", tags = ["Задачи"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiIssueActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(
        responseCode = "422", description = "Требуется заполнить обязательные поля",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PatchMapping("/issues/{issueId}")
    fun updateIssue(
        @PathVariable issueId: String,
        @RequestBody body: UpdateIssueBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.updateIssue(actorId(), activeSource(), issueId, body.patch, body.customPatch)
        return actionResponse(res, session)
    }

    @Operation(summary = "Удалить задачу", tags = ["Задачи"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/issues/{issueId}")
    fun deleteIssue(
        @PathVariable issueId: String,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.deleteIssue(actorId(), issueId)
        return actionResponse(res, session)
    }

    @Operation(summary = "Сохранить чек-листы задачи", tags = ["Задачи"])
    @ApiResponse(responseCode = "200", description = "Чек-листы сохранены",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiIssueActionResponse::class))])
    @ApiResponse(responseCode = "409", description = "Задача была изменена в другом запросе", content = [Content()])
    @PutMapping("/issues/{issueId}/checklists")
    fun saveIssueChecklists(@PathVariable issueId: String, @RequestBody body: ReplaceChecklistsRequest, session: HttpSession) =
        actionResponse(UiActionResult(true, data = store.replaceChecklists(actorId(), issueId, body, activeSource())), session)

    @Operation(summary = "Добавить комментарий", tags = ["Задачи"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiCommentRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/issues/{issueId}/comments")
    fun addComment(
        @PathVariable issueId: String,
        @RequestBody body: Map<String, String?>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.addComment(actorId(), issueId, body["text"].orEmpty(), body["replyToId"])
        return actionResponse(res, session)
    }

    @Operation(summary = "Редактировать комментарий", tags = ["Задачи"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json")]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PatchMapping("/issues/{issueId}/comments/{commentId}")
    fun editComment(
        @PathVariable issueId: String,
        @PathVariable commentId: String,
        @RequestBody body: Map<String, String?>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.editComment(actorId(), issueId, commentId, body["text"].orEmpty())
        return actionResponse(res, session)
    }

    @Operation(summary = "Удалить комментарий", tags = ["Задачи"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/issues/{issueId}/comments/{commentId}")
    fun deleteComment(
        @PathVariable issueId: String,
        @PathVariable commentId: String,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.deleteComment(actorId(), issueId, commentId)
        return actionResponse(res, session)
    }

    @Operation(summary = "Связать задачи", tags = ["Задачи"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiLinkRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiLinkActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/issues/{issueId}/links")
    fun createLink(
        @PathVariable issueId: String,
        @RequestBody body: Map<String, String>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.createLink(
            actorId = actorId(),
            source = activeSource(),
            sourceId = issueId,
            targetId = body["targetIssueId"].orEmpty(),
            linkTypeId = body["linkTypeId"].orEmpty()
        )
        return actionResponse(res, session)
    }

    @Operation(summary = "Удалить связь задач", tags = ["Задачи"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Связь не найдена или недоступна",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/links/{linkId}")
    fun deleteLink(@PathVariable linkId: String, session: HttpSession): ResponseEntity<Map<String, Any?>> =
        actionResponse(store.deleteVisibleLink(actorId(), linkId), session)

    // --- Boards ---
    data class CreateBoardBody(
        val projectId: String = "",
        val name: String = "",
        val groupBy: String = "status",
        val groupFieldId: String? = null,
        val columns: List<UiBoardColumn>? = null,
        val filterMatchMode: String? = null,
        val filterConditions: List<UiBoardCondition>? = null,
        val groupRegexSource: String? = null,
        val groupRegexPattern: String? = null,
        val groupRegexIndex: Int? = null
    )

    @Operation(summary = "Создать доску", tags = ["Доски"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiBoardActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/boards")
    fun createBoard(@RequestBody body: CreateBoardBody, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.createBoard(
            actorId(),
            body.projectId,
            body.name,
            body.groupBy,
            body.groupFieldId,
            body.columns,
            body.filterMatchMode,
            body.filterConditions,
            body.groupRegexSource,
            body.groupRegexPattern,
            body.groupRegexIndex
        )
        return actionResponse(res, session)
    }

    @Operation(summary = "Удалить доску", tags = ["Доски"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/boards/{boardId}")
    fun deleteBoard(@PathVariable boardId: String, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.deleteBoard(actorId(), boardId)
        return actionResponse(res, session)
    }

    data class MoveCardBody(
        val issueId: String = "",
        val fromColId: String = "",
        val toColId: String = "",
        val extraFields: Map<String, Any?> = emptyMap(),
        val targetIssueId: String? = null,
        val placement: String? = null
    )

    @Operation(summary = "Перенести карточку в другую колонку", tags = ["Доски"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiIssueActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(
        responseCode = "422", description = "Требуется заполнить обязательные поля",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/boards/{boardId}/move")
    fun moveCard(
        @PathVariable boardId: String,
        @RequestBody body: MoveCardBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.moveCard(
            actorId = actorId(),
            source = activeSource(),
            boardId = boardId,
            issueId = body.issueId,
            fromColId = body.fromColId,
            toColId = body.toColId,
            extraFields = body.extraFields,
            targetIssueId = body.targetIssueId,
            placement = body.placement
        )
        return actionResponse(res, session)
    }

    data class MoveCardsBody(val cards: List<UiCardMove>, val toColId: String)

    data class BulkIssuesBody(
        val issueIds: List<String> = emptyList(),
        val action: String = "",
        val statusId: String? = null,
        val priorityId: String? = null,
        val assigneeId: String? = null,
        val typeId: String? = null,
        val tags: List<String> = emptyList(),
        val cardColor: String? = null
    )

    @Operation(
        summary = "Массовое действие над выбранными задачами",
        description = "Выполняет массовое изменение поля (приоритет, исполнитель, статус, тип, теги, цвет карточки), архивацию или удаление выбранных задач проекта.",
        tags = ["Задачи"]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат по каждой выбранной задаче",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiBulkIssuesActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Некорректные параметры массового действия",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/projects/{projectId}/issues/bulk")
    fun bulkUpdateIssues(
        @PathVariable projectId: String,
        @RequestBody body: BulkIssuesBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> =
        actionResponse(
            store.bulkUpdateIssues(
                actorId = actorId(),
                source = activeSource(),
                projectId = projectId,
                issueIds = body.issueIds,
                action = body.action,
                statusId = body.statusId,
                priorityId = body.priorityId,
                assigneeId = body.assigneeId,
                typeId = body.typeId,
                tags = body.tags,
                cardColor = body.cardColor
            ),
            session
        )

    @Operation(
        summary = "Перенести выбранные задачи в колонку",
        description = "Проверка workflow выполняется для каждой карточки. Допустимые переносы сохраняются вместе, отклонённые возвращаются с причинами.",
        tags = ["Доски"]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат по каждой выбранной задаче",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiBulkMoveActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Доска, колонка или список задач недоступны для переноса",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/boards/{boardId}/cards/move")
    fun moveCards(
        @PathVariable boardId: String,
        @RequestBody body: MoveCardsBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> =
        actionResponse(store.moveCards(actorId(), activeSource(), boardId, body.cards, body.toColId), session)

    @Operation(summary = "Изменить порядок колонок", tags = ["Доски"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiReorderColumnsRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @PostMapping("/boards/{boardId}/columns/reorder")
    fun reorderColumns(
        @PathVariable boardId: String,
        @RequestBody body: Map<String, String>,
        session: HttpSession
    ): Map<String, Any?> {
        val ok = store.reorderColumns(actorId(), boardId, body["fromColId"].orEmpty(), body["toColId"].orEmpty())
        return mapOf("ok" to ok, "state" to snapshot(session))
    }

    @Operation(summary = "Изменить порядок карточек", tags = ["Доски"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiReorderCardRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @PostMapping("/boards/{boardId}/cards/reorder")
    fun reorderCard(
        @PathVariable boardId: String,
        @RequestBody body: Map<String, Any?>,
        session: HttpSession
    ): Map<String, Any?> {
        val targetIssueId = body["targetIssueId"] as? String
        val reordered = store.reorderCard(
            actorId(),
            boardId,
            body["colId"]?.toString().orEmpty(),
            body["issueId"]?.toString().orEmpty(),
            (body["dir"] as? Number)?.toInt() ?: 0,
            targetIssueId,
            body["placement"] as? String
        )
        if (targetIssueId != null && !reordered) {
            return mapOf("ok" to false, "error" to "Не удалось изменить порядок карточек в колонке.", "state" to snapshot(session))
        }
        return mapOf("ok" to true, "state" to snapshot(session))
    }

    data class PatchBoardBody(
        val name: String? = null,
        val groupBy: String? = null,
        val groupFieldId: String? = null,
        val columns: List<UiBoardColumn>? = null,
        val sortBy: String? = null,
        val visibleFields: List<String>? = null,
        val filterMatchMode: String? = null,
        val filterConditions: List<UiBoardCondition>? = null,
        val groupRegexSource: String? = null,
        val groupRegexPattern: String? = null,
        val groupRegexIndex: Int? = null
    )

    @Operation(summary = "Обновить настройки и группировку доски", tags = ["Доски"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiBoardActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PatchMapping("/boards/{boardId}")
    fun patchBoard(
        @PathVariable boardId: String,
        @RequestBody body: PatchBoardBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.updateBoard(
            actorId = actorId(),
            boardId = boardId,
            name = body.name,
            groupBy = body.groupBy,
            groupFieldId = body.groupFieldId,
            columns = body.columns,
            sortBy = body.sortBy,
            visibleFields = body.visibleFields,
            filterMatchMode = body.filterMatchMode,
            filterConditions = body.filterConditions,
            groupRegexSource = body.groupRegexSource,
            groupRegexPattern = body.groupRegexPattern,
            groupRegexIndex = body.groupRegexIndex
        )
        return actionResponse(res, session)
    }

    // --- Canvases ---
    @Operation(summary = "Создать холст", tags = ["Холсты"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiCreateCanvasRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiCanvasActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "403", description = "Недостаточно прав",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/canvases")
    fun createCanvas(@RequestBody body: Map<String, String>, session: HttpSession): ResponseEntity<Map<String, Any?>> =
        actionResponse(store.createCanvas(actorId(), body["projectId"].orEmpty(), body["name"]), session, HttpStatus.FORBIDDEN)

    @Operation(summary = "Переименовать холст", tags = ["Холсты"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiNameRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiCanvasActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PatchMapping("/canvases/{canvasId}")
    fun renameCanvas(
        @PathVariable canvasId: String,
        @RequestBody body: Map<String, String>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.renameCanvas(actorId(), canvasId, body["name"].orEmpty())
        return actionResponse(res, session)
    }

    @Operation(summary = "Удалить холст", tags = ["Холсты"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/canvases/{canvasId}")
    fun deleteCanvas(@PathVariable canvasId: String, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.deleteCanvas(actorId(), canvasId)
        return actionResponse(res, session)
    }

    data class AddNodeBody(
        val kind: String = "sticky",
        val x: Int = 120,
        val y: Int = 120,
        val width: Int? = null,
        val height: Int? = null,
        val text: String? = null,
        val title: String? = null,
        val issueId: String? = null
    )

    @Operation(summary = "Добавить элемент холста", tags = ["Холсты"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiNodeActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "403", description = "Недостаточно прав",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(responseCode = "404", description = "Объект не найден", content = [Content()])
    @PostMapping("/canvases/{canvasId}/nodes")
    fun addCanvasNode(
        @PathVariable canvasId: String,
        @RequestBody body: AddNodeBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val cv = store.canvases.find { it.id == canvasId }
            ?: return ResponseEntity.notFound().build()
        val uid = actorId()
        if (!store.canEditProject(uid, cv.projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Только чтение."))
        }
        if (body.issueId != null) {
            val issue = store.getIssueById(body.issueId)
            val workspaceId = store.getProject(cv.projectId)?.workspaceId
            if (issue == null || issue.workspaceId != workspaceId || !canReadIssue(uid, issue.id)) {
                return ResponseEntity.notFound().build()
            }
        }
        val node = UiCanvasNode(
            id = "n-${UUID.randomUUID().toString().take(6)}",
            kind = body.kind,
            x = body.x,
            y = body.y,
            width = body.width ?: if (body.kind == "section") 340 else null,
            height = body.height ?: if (body.kind == "section") 240 else null,
            text = body.text ?: if (body.kind == "sticky") "Новая заметка" else null,
            title = body.title ?: if (body.kind == "section") "Новая секция" else null,
            issueId = body.issueId
        )
        cv.nodes += node
        store.persist()
        return ResponseEntity.ok(mapOf("ok" to true, "data" to node, "state" to snapshot(session)))
    }

    data class PatchNodeBody(
        val x: Int? = null,
        val y: Int? = null,
        val width: Int? = null,
        val height: Int? = null,
        val text: String? = null,
        val title: String? = null,
        val expectedVersion: Int? = null
    )

    @Operation(summary = "Обновить элемент холста", tags = ["Холсты"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiNodeActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "403", description = "Недостаточно прав",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(responseCode = "404", description = "Объект не найден", content = [Content()])
    @ApiResponse(
        responseCode = "409", description = "Версия элемента холста изменилась",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PatchMapping("/canvases/{canvasId}/nodes/{nodeId}")
    fun patchCanvasNode(
        @PathVariable canvasId: String,
        @PathVariable nodeId: String,
        @RequestBody body: PatchNodeBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val cv = store.canvases.find { it.id == canvasId } ?: return ResponseEntity.notFound().build()
        val uid = actorId()
        if (!store.canEditProject(uid, cv.projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Только чтение."))
        }
        val node = cv.nodes.find { it.id == nodeId } ?: return ResponseEntity.notFound().build()
        if (listOfNotNull(node.issueId, node.linkedIssueId).any { !canReadIssue(uid, it) }) {
            return ResponseEntity.notFound().build()
        }
        if (body.expectedVersion != null && body.expectedVersion != node.version) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(
                mapOf(
                    "ok" to false,
                    "error" to "Конфликт версий элемента холста (ожидалась v${body.expectedVersion}, текущая v${node.version}).",
                    "state" to snapshot(session)
                )
            )
        }
        body.x?.let { node.x = it }
        body.y?.let { node.y = it }
        body.width?.let { node.width = it }
        body.height?.let { node.height = it }
        body.text?.let { node.text = it }
        body.title?.let { node.title = it }
        node.version += 1
        store.persist()
        return ResponseEntity.ok(mapOf("ok" to true, "data" to node, "state" to snapshot(session)))
    }

    data class BatchMoveItem(val nodeId: String, val x: Int, val y: Int, val expectedVersion: Int? = null)
    data class BatchMoveBody(val moves: List<BatchMoveItem> = emptyList())

    @Operation(summary = "Переместить несколько элементов холста с проверкой версий", tags = ["Холсты"])
    @ApiResponse(responseCode = "200", description = "Результат операции", content = [Content(mediaType = "application/json")])
    @PostMapping("/canvases/{canvasId}/nodes/batch-move")
    fun batchMoveCanvasNodes(
        @PathVariable canvasId: String,
        @RequestBody body: BatchMoveBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> = synchronized(store) {
        val cv = store.canvases.find { it.id == canvasId } ?: return@synchronized ResponseEntity.notFound().build()
        val uid = actorId()
        if (!store.canEditProject(uid, cv.projectId)) {
            return@synchronized ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Только чтение."))
        }
        val byId = cv.nodes.associateBy { it.id }
        val conflicts = mutableListOf<String>()
        val targets = mutableListOf<Pair<UiCanvasNode, BatchMoveItem>>()
        for (move in body.moves) {
            val node = byId[move.nodeId] ?: continue
            if (listOfNotNull(node.issueId, node.linkedIssueId).any { !canReadIssue(uid, it) }) {
                return@synchronized ResponseEntity.notFound().build()
            }
            if (move.expectedVersion != null && move.expectedVersion != node.version) {
                val label = node.title?.takeIf { it.isNotBlank() }
                    ?: node.issueId?.let { store.getIssueById(it)?.key }
                    ?: node.text?.take(24)?.takeIf { it.isNotBlank() }
                    ?: node.id
                conflicts += "$label (v${move.expectedVersion} ≠ v${node.version})"
            } else {
                targets += node to move
            }
        }
        if (conflicts.isNotEmpty()) {
            return@synchronized ResponseEntity.status(HttpStatus.CONFLICT).body(
                mapOf(
                    "ok" to false,
                    "error" to "Конфликт версий для элементов: ${conflicts.joinToString(", ")}. Загружено актуальное состояние.",
                    "conflicts" to conflicts,
                    "state" to snapshot(session)
                )
            )
        }
        for ((node, move) in targets) {
            node.x = move.x
            node.y = move.y
            node.version += 1
        }
        if (targets.isNotEmpty()) store.persist()
        ResponseEntity.ok(mapOf("ok" to true, "data" to targets.map { it.first }, "state" to snapshot(session)))
    }

    @Operation(summary = "Удалить элемент холста", tags = ["Холсты"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "403", description = "Недостаточно прав",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(responseCode = "404", description = "Объект не найден", content = [Content()])
    @DeleteMapping("/canvases/{canvasId}/nodes/{nodeId}")
    fun deleteCanvasNode(
        @PathVariable canvasId: String,
        @PathVariable nodeId: String,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val cv = store.canvases.find { it.id == canvasId } ?: return ResponseEntity.notFound().build()
        if (!store.canEditProject(actorId(), cv.projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Только чтение."))
        }
        cv.nodes.removeIf { it.id == nodeId }
        cv.edges.removeIf { it.source == nodeId || it.target == nodeId }
        store.persist()
        return ResponseEntity.ok(mapOf("ok" to true, "state" to snapshot(session)))
    }

    @Operation(summary = "Добавить стрелку на холсте", tags = ["Холсты"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiCreateEdgeRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEdgeActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(
        responseCode = "403", description = "Недостаточно прав",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(responseCode = "404", description = "Объект не найден", content = [Content()])
    @PostMapping("/canvases/{canvasId}/edges")
    fun addCanvasEdge(
        @PathVariable canvasId: String,
        @RequestBody body: Map<String, String>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val cv = store.canvases.find { it.id == canvasId } ?: return ResponseEntity.notFound().build()
        if (!store.canEditProject(actorId(), cv.projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Только чтение."))
        }
        val src = body["source"].orEmpty()
        val tgt = body["target"].orEmpty()
        if (src.isBlank() || tgt.isBlank() || src == tgt) {
            return ResponseEntity.badRequest().body(mapOf("ok" to false, "error" to "Некорректная связь."))
        }
        val edge = UiCanvasEdge(
            id = "e-${UUID.randomUUID().toString().take(6)}",
            source = src,
            target = tgt,
            label = body["label"]?.trim()?.ifBlank { "связан с" } ?: "связан с"
        )
        cv.edges += edge
        store.persist()
        return ResponseEntity.ok(mapOf("ok" to true, "data" to edge, "state" to snapshot(session)))
    }

    @Operation(summary = "Изменить стрелку или создать связь задач", tags = ["Холсты"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiUpdateEdgeRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEdgeActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(
        responseCode = "403", description = "Недостаточно прав",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(responseCode = "404", description = "Объект не найден", content = [Content()])
    @PatchMapping("/canvases/{canvasId}/edges/{edgeId}")
    fun patchCanvasEdge(
        @PathVariable canvasId: String,
        @PathVariable edgeId: String,
        @RequestBody body: Map<String, String?>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val cv = store.canvases.find { it.id == canvasId } ?: return ResponseEntity.notFound().build()
        val uid = actorId()
        if (!store.canEditProject(uid, cv.projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Только чтение."))
        }
        val edge = cv.edges.find { it.id == edgeId } ?: return ResponseEntity.notFound().build()
        val visibleCanvas = cv.withVisibleTasks { canReadIssue(uid, it) }
        if (visibleCanvas.nodes.any { it.kind == "restricted" && (it.id == edge.source || it.id == edge.target) }) {
            return ResponseEntity.notFound().build()
        }
        body["label"]?.let { edge.label = it }
        val promoteLinkTypeId = body["promoteLinkTypeId"]
        if (!promoteLinkTypeId.isNullOrBlank()) {
            val srcNode = cv.nodes.find { it.id == edge.source }
            val tgtNode = cv.nodes.find { it.id == edge.target }
            val srcIss = srcNode?.issueId ?: srcNode?.linkedIssueId
            val tgtIss = tgtNode?.issueId ?: tgtNode?.linkedIssueId
            if (srcIss != null && tgtIss != null) {
                val res = store.createLink(actorId(), activeSource(), srcIss, tgtIss, promoteLinkTypeId)
                if (!res.ok) return actionResponse(res, session)
                edge.linkedTrackerLinkId = res.data?.id
            }
        }
        store.persist()
        return ResponseEntity.ok(mapOf("ok" to true, "data" to edge, "state" to snapshot(session)))
    }

    @Operation(summary = "Удалить стрелку на холсте", tags = ["Холсты"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "403", description = "Недостаточно прав",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(responseCode = "404", description = "Объект не найден", content = [Content()])
    @DeleteMapping("/canvases/{canvasId}/edges/{edgeId}")
    fun deleteCanvasEdge(
        @PathVariable canvasId: String,
        @PathVariable edgeId: String,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val cv = store.canvases.find { it.id == canvasId } ?: return ResponseEntity.notFound().build()
        if (!store.canEditProject(actorId(), cv.projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Только чтение."))
        }
        cv.edges.removeIf { it.id == edgeId }
        store.persist()
        return ResponseEntity.ok(mapOf("ok" to true, "state" to snapshot(session)))
    }

    @Operation(summary = "Преобразовать заметку в задачу", tags = ["Холсты"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiIssueActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(responseCode = "404", description = "Объект не найден", content = [Content()])
    @ApiResponse(
        responseCode = "422", description = "Требуется заполнить обязательные поля",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/canvases/{canvasId}/nodes/{nodeId}/convert-to-issue")
    fun convertStickyToIssue(
        @PathVariable canvasId: String,
        @PathVariable nodeId: String,
        @RequestBody body: CreateIssueBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> = synchronized(store) {
        val cv = store.canvases.find { it.id == canvasId } ?: return@synchronized ResponseEntity.notFound().build()
        val actor = actorId()
        if (!store.canEditProject(actor, cv.projectId)) {
            return@synchronized ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Только чтение."))
        }
        val node = cv.nodes.find { it.id == nodeId } ?: return@synchronized ResponseEntity.notFound().build()
        if (listOfNotNull(node.issueId, node.linkedIssueId).any { !canReadIssue(actor, it) }) {
            return@synchronized ResponseEntity.notFound().build()
        }
        if (node.kind != "sticky") {
            return@synchronized actionResponse(UiActionResult<UiIssue>(false, error = "В задачу можно преобразовать только стикер."), session)
        }
        val linkedId = node.linkedIssueId ?: node.issueId
        if (linkedId != null) {
            val linked = store.getIssueById(linkedId) ?: return@synchronized ResponseEntity.notFound().build()
            return@synchronized actionResponse(UiActionResult(true, data = linked, replayed = true), session)
        }
        val workspaceId = store.getProject(cv.projectId)?.workspaceId
        val target = store.getProject(body.projectId.ifBlank { cv.projectId })?.takeIf {
            it.workspaceId == workspaceId && store.canAccessProject(actor, it.id)
        } ?: return@synchronized ResponseEntity.notFound().build()
        if (!store.canEditProject(actor, target.id)) {
            return@synchronized ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Нет прав на создание задач в этом проекте."))
        }
        if (body.requesterId != null && !store.canAccessProject(body.requesterId, target.id)) {
            return@synchronized actionResponse(UiActionResult<UiIssue>(false, error = "Инициатору нужен доступ к проекту."), session)
        }
        val res = store.createIssue(
            actorId = actor,
            source = activeSource(),
            projectId = target.id,
            title = body.title.ifBlank { node.text?.lines()?.firstOrNull().orEmpty() },
            description = body.description,
            typeId = body.typeId,
            priorityId = body.priorityId,
            assigneeId = body.assigneeId,
            requesterId = body.requesterId,
            dueDate = body.dueDate,
            tags = body.tags,
            parentId = body.parentId,
            customFields = body.customFields,
            cardColor = body.cardColor,
            sticky = node
        )
        actionResponse(res, session)
    }

    // --- Project Settings ---
    data class IssueDefaultsBody(val typeId: String? = null, val priorityId: String? = null)

    @Operation(summary = "Установить тип и приоритет новых задач по умолчанию", tags = ["Настройки проектов"])
    @ApiResponse(
        responseCode = "200", description = "Настройки сохранены",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiProjectActionResponse::class))]
    )
    @PatchMapping("/projects/{projectId}/defaults")
    fun updateIssueDefaults(
        @PathVariable projectId: String,
        @RequestBody body: IssueDefaultsBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> =
        actionResponse(store.updateIssueDefaults(actorId(), projectId, body.typeId, body.priorityId), session)

    data class ProjectOrderBody(val kind: UiProjectOrder, val itemIds: List<String>, val typeId: String? = null)

    @Operation(summary = "Изменить порядок элементов проекта или переходов workflow", tags = ["Настройки проектов"])
    @ApiResponse(
        responseCode = "200", description = "Порядок сохранён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiProjectActionResponse::class))]
    )
    @PatchMapping("/projects/{projectId}/order")
    fun updateProjectOrder(
        @PathVariable projectId: String,
        @RequestBody body: ProjectOrderBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> =
        actionResponse(store.updateProjectOrder(actorId(), projectId, body.kind, body.itemIds, body.typeId), session)

    @Operation(summary = "Обновить проект", tags = ["Проекты"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiProjectUpdateRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiProjectActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PatchMapping("/projects/{projectId}")
    fun updateProject(
        @PathVariable projectId: String,
        @RequestBody body: Map<String, Any?>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.updateProject(
            actorId = actorId(),
            projectId = projectId,
            name = body["name"] as? String,
            description = body["description"] as? String,
            isPrivate = body["isPrivate"] as? Boolean,
            slug = body["slug"] as? String
        )
        return actionResponse(res, session)
    }

    @Operation(summary = "Удалить проект", tags = ["Проекты"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/projects/{projectId}")
    fun deleteProject(@PathVariable projectId: String, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.deleteProject(actorId(), projectId)
        return actionResponse(res, session)
    }

    @Operation(summary = "Добавить пользовательское поле", tags = ["Настройки проектов"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiCreateFieldRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(
        responseCode = "403", description = "Недостаточно прав",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @ApiResponse(responseCode = "404", description = "Объект не найден", content = [Content()])
    @PostMapping("/projects/{projectId}/fields")
    fun addField(
        @PathVariable projectId: String,
        @RequestBody body: Map<String, Any?>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.addCustomField(
            actorId = actorId(),
            projectId = projectId,
            name = body["name"]?.toString().orEmpty(),
            type = body["type"]?.toString().orEmpty(),
            description = body["description"]?.toString().orEmpty(),
            required = body["required"] == true,
            optionsRaw = body["optionsRaw"]?.toString().orEmpty(),
            sourceField = body["sourceField"] as? String,
            pattern = body["pattern"] as? String,
            groupIndex = (body["groupIndex"] as? Number)?.toInt() ?: 1,
            fallbackValue = body["fallbackValue"] as? String,
            applicableTypeIds = stringIds(body["applicableTypeIds"]).orEmpty(),
            defaultValue = body["defaultValue"]
        )
        return actionResponse(res, session)
    }

    @Operation(summary = "Обновить пользовательское поле", tags = ["Настройки проектов"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiCreateFieldRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PatchMapping("/projects/{projectId}/fields/{fieldId}")
    fun updateField(
        @PathVariable projectId: String,
        @PathVariable fieldId: String,
        @RequestBody body: Map<String, Any?>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.updateCustomField(
            actorId = actorId(),
            projectId = projectId,
            fieldId = fieldId,
            name = body["name"] as? String,
            description = body["description"] as? String,
            required = body["required"] as? Boolean,
            optionsRaw = body["optionsRaw"] as? String,
            sourceField = body["sourceField"] as? String,
            pattern = body["pattern"] as? String,
            groupIndex = (body["groupIndex"] as? Number)?.toInt(),
            fallbackValue = body["fallbackValue"] as? String,
            applicableTypeIds = stringIds(body["applicableTypeIds"]),
            defaultValue = body["defaultValue"],
            updateDefault = body.containsKey("defaultValue")
        )
        return actionResponse(res, session)
    }

    @Operation(summary = "Переключить архивный статус поля", tags = ["Настройки проектов"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @PostMapping("/projects/{projectId}/fields/{fieldId}/archive")
    fun toggleArchiveField(@PathVariable projectId: String, @PathVariable fieldId: String, session: HttpSession) =
        actionResponse(store.toggleFieldArchive(actorId(), projectId, fieldId), session)

    @Operation(summary = "Архивировать или восстановить вариант списочного поля", tags = ["Настройки проектов"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @PostMapping("/projects/{projectId}/fields/{fieldId}/options/{optionId}/archive")
    fun toggleArchiveFieldOption(
        @PathVariable projectId: String,
        @PathVariable fieldId: String,
        @PathVariable optionId: String,
        session: HttpSession,
        @RequestBody(required = false) body: DictionaryArchiveBody?
    ) = actionResponse(store.toggleFieldOptionArchive(actorId(), projectId, fieldId, optionId, body?.replacementId), session)

    @Operation(summary = "Удалить пользовательское поле", tags = ["Настройки проектов"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/projects/{projectId}/fields/{fieldId}")
    fun deleteField(@PathVariable projectId: String, @PathVariable fieldId: String, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.deleteCustomField(actorId(), projectId, fieldId)
        return actionResponse(res, session)
    }

    @Operation(summary = "Добавить статус задачи", tags = ["Настройки проектов"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiNameAndColorRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @PostMapping("/projects/{projectId}/statuses")
    fun addStatus(@PathVariable projectId: String, @RequestBody body: DictionaryStatusBody, session: HttpSession) =
        actionResponse(store.saveStatus(actorId(), projectId, null, body.name, body.color, body.category), session)

    data class DictionaryStatusBody(val name: String, val color: String? = null, val category: String? = null)
    data class DictionaryPriorityBody(val name: String)
    data class DictionaryArchiveBody(val replacementId: String? = null)

    @Operation(summary = "Изменить подпись, цвет или категорию статуса", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Сохранено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))])
    @PatchMapping("/projects/{projectId}/statuses/{statusId}")
    fun editStatus(@PathVariable projectId: String, @PathVariable statusId: String, @RequestBody body: DictionaryStatusBody, session: HttpSession) =
        actionResponse(store.saveStatus(actorId(), projectId, statusId, body.name, body.color, body.category), session)

    @Operation(summary = "Архивировать или восстановить статус", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Сохранено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))])
    @PostMapping("/projects/{projectId}/statuses/{statusId}/archive")
    fun toggleArchiveStatus(@PathVariable projectId: String, @PathVariable statusId: String, session: HttpSession,
        @RequestBody(required = false) body: DictionaryArchiveBody?) =
        actionResponse(store.toggleStatusArchive(actorId(), projectId, statusId, body?.replacementId), session)

    @Operation(summary = "Добавить приоритет", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Сохранено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))])
    @PostMapping("/projects/{projectId}/priorities")
    fun addPriority(@PathVariable projectId: String, @RequestBody body: DictionaryPriorityBody, session: HttpSession) =
        actionResponse(store.savePriority(actorId(), projectId, null, body.name), session)

    @Operation(summary = "Переименовать приоритет", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Сохранено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))])
    @PatchMapping("/projects/{projectId}/priorities/{id}")
    fun editPriority(@PathVariable projectId: String, @PathVariable id: String, @RequestBody body: DictionaryPriorityBody, session: HttpSession) =
        actionResponse(store.savePriority(actorId(), projectId, id, body.name), session)

    @Operation(summary = "Архивировать или восстановить приоритет", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Сохранено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))])
    @PostMapping("/projects/{projectId}/priorities/{id}/archive")
    fun archivePriority(@PathVariable projectId: String, @PathVariable id: String, session: HttpSession,
        @RequestBody(required = false) body: DictionaryArchiveBody?) =
        actionResponse(store.togglePriorityArchive(actorId(), projectId, id, body?.replacementId), session)

    @Operation(summary = "Удалить приоритет", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Удалено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))])
    @DeleteMapping("/projects/{projectId}/priorities/{id}")
    fun deletePriority(@PathVariable projectId: String, @PathVariable id: String, session: HttpSession) =
        actionResponse(store.deletePriority(actorId(), projectId, id), session)

    data class CreateTypeBody(val name: String = "", val color: String? = null, val initialStatusId: String? = null)
    data class LinkTypeBody(
        val name: String = "",
        val forwardLabel: String = "",
        val inverseLabel: String? = null,
        val symmetric: Boolean = false
    )

    @Operation(summary = "Добавить тип связи", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Сохранено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))])
    @PostMapping("/projects/{projectId}/link-types")
    fun addLinkType(@PathVariable projectId: String, @RequestBody body: LinkTypeBody, session: HttpSession) =
        actionResponse(store.saveLinkType(actorId(), projectId, null, body.name, body.forwardLabel, body.inverseLabel, body.symmetric), session)

    @Operation(summary = "Изменить тип связи", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Сохранено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))])
    @PatchMapping("/projects/{projectId}/link-types/{linkTypeId}")
    fun editLinkType(@PathVariable projectId: String, @PathVariable linkTypeId: String, @RequestBody body: LinkTypeBody, session: HttpSession) =
        actionResponse(store.saveLinkType(actorId(), projectId, linkTypeId, body.name, body.forwardLabel, body.inverseLabel, body.symmetric), session)

    @Operation(summary = "Архивировать или восстановить тип связи", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Сохранено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))])
    @PostMapping("/projects/{projectId}/link-types/{linkTypeId}/archive")
    fun archiveLinkType(@PathVariable projectId: String, @PathVariable linkTypeId: String, session: HttpSession) =
        actionResponse(store.toggleLinkTypeArchive(actorId(), projectId, linkTypeId), session)

    @Operation(summary = "Удалить тип связи", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Удалено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))])
    @DeleteMapping("/projects/{projectId}/link-types/{linkTypeId}")
    fun deleteLinkType(@PathVariable projectId: String, @PathVariable linkTypeId: String, session: HttpSession) =
        actionResponse(store.deleteLinkType(actorId(), projectId, linkTypeId), session)

    @Operation(summary = "Архивировать или восстановить тип задачи", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Сохранено", content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))])
    @PostMapping("/projects/{projectId}/types/{id}/archive")
    fun archiveType(@PathVariable projectId: String, @PathVariable id: String, session: HttpSession,
        @RequestBody(required = false) body: DictionaryArchiveBody?) =
        actionResponse(store.toggleTypeArchive(actorId(), projectId, id, body?.replacementId), session)

    @Operation(summary = "Удалить статус задачи", tags = ["Настройки проектов"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/projects/{projectId}/statuses/{statusId}")
    fun deleteStatus(@PathVariable projectId: String, @PathVariable statusId: String, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.deleteStatus(actorId(), projectId, statusId)
        return actionResponse(res, session)
    }

    @Operation(summary = "Добавить тип задач", tags = ["Настройки проектов"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiNameAndColorRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @PostMapping("/projects/{projectId}/types")
    fun addType(@PathVariable projectId: String, @RequestBody body: CreateTypeBody, session: HttpSession) =
        actionResponse(store.createIssueType(actorId(), projectId, body.name, body.color, body.initialStatusId), session)

    @Operation(summary = "Изменить рабочий процесс и иерархию типа задач", tags = ["Настройки проектов"])
    @ApiResponse(responseCode = "200", description = "Настройки сохранены",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))])
    @ApiResponse(responseCode = "400", description = "Настройки отклонены",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))])
    @PatchMapping("/projects/{projectId}/types/{typeId}")
    fun updateType(@PathVariable projectId: String, @PathVariable typeId: String,
        @RequestBody body: UiIssueTypePatch, session: HttpSession
    ) = actionResponse(store.updateIssueType(actorId(), projectId, typeId, body), session)

    @Operation(summary = "Удалить тип задач", tags = ["Настройки проектов"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/projects/{projectId}/types/{typeId}")
    fun deleteType(@PathVariable projectId: String, @PathVariable typeId: String, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.deleteIssueType(actorId(), projectId, typeId)
        return actionResponse(res, session)
    }

    @Operation(summary = "Изменить видимость проекта", tags = ["Проекты"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiProjectPrivacyRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @PatchMapping("/projects/{projectId}/privacy")
    fun togglePrivacy(@PathVariable projectId: String, @RequestBody body: Map<String, Boolean>, session: HttpSession): Map<String, Any?> {
        val proj = store.getProject(projectId)
        if (proj != null && store.canAdminProject(actorId(), projectId)) {
            proj.isPrivate = body["isPrivate"] == true
            store.persist()
        }
        return mapOf("ok" to true, "state" to snapshot(session))
    }

    @Operation(summary = "Изменить роль участника проекта", tags = ["Учётные записи и доступ"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiRoleRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PutMapping("/projects/{projectId}/members/{targetUserId}")
    fun setProjectMember(
        @PathVariable projectId: String,
        @PathVariable targetUserId: String,
        @RequestBody body: Map<String, String>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.setUserProjectAccess(actorId(), projectId, targetUserId, body["role"].orEmpty())
        return actionResponse(res, session)
    }

    // --- Workspace Settings ---
    @Operation(summary = "Выпустить интеграционный токен", tags = ["Токены"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiCreateTokenRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiTokenActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/workspaces/{workspaceId}/tokens")
    fun createToken(
        @PathVariable workspaceId: String,
        @RequestBody body: Map<String, Any?>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.issueToken(
            actorId = actorId(),
            workspaceId = workspaceId,
            name = body["name"]?.toString().orEmpty(),
            channel = body["channel"]?.toString() ?: "REST API",
            profile = body["profile"]?.toString() ?: "scoped_workspace",
            days = (body["expiresInDays"] as? Number)?.toInt() ?: 30,
            projectIds = stringIds(body["projectIds"])
        )
        return actionResponse(res, session)
    }

    @Operation(summary = "Отозвать интеграционный токен", tags = ["Токены"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Токен не найден или недоступен",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/tokens/{tokenId}/revoke")
    fun revokeToken(@PathVariable tokenId: String, session: HttpSession): ResponseEntity<Map<String, Any?>> =
        actionResponse(store.revokeToken(actorId(), tokenId), session)

    @Operation(summary = "Удалить интеграционный токен", tags = ["Токены"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @DeleteMapping("/tokens/{tokenId}")
    fun deleteToken(@PathVariable tokenId: String, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.deleteToken(actorId(), tokenId)
        return actionResponse(res, session)
    }

    @Operation(summary = "Создать проект из шаблона", tags = ["Проекты"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiCreateProjectRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiProjectActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PostMapping("/workspaces/{workspaceId}/projects")
    fun createProject(
        @PathVariable workspaceId: String,
        @RequestBody body: Map<String, Any?>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.createProjectFromTemplate(
            actorId = actorId(),
            workspaceId = workspaceId,
            templateId = body["templateId"]?.toString().orEmpty(),
            name = body["name"]?.toString().orEmpty(),
            key = body["key"]?.toString().orEmpty(),
            description = body["description"]?.toString().orEmpty(),
            isPrivate = body["isPrivate"] == true,
            slug = body["slug"] as? String
        )
        return actionResponse(res, session)
    }

    data class SaveProjectTemplateBody(
        val name: String = "",
        val description: String = "",
        val baseTemplateId: String? = null,
        val statuses: List<UiStatus>? = null,
        val priorities: List<UiPriority>? = null,
        val issueTypes: List<UiIssueType>? = null,
        val customFields: List<UiCustomField>? = null,
        val linkTypes: List<UiLinkType>? = null
    )

    @Operation(summary = "Сохранить настройки проекта как шаблон пространства", tags = ["Проекты"])
    @ApiResponse(responseCode = "200", description = "Результат операции", content = [Content(mediaType = "application/json")])
    @PostMapping("/projects/{projectId}/save-as-template")
    fun saveProjectAsTemplate(
        @PathVariable projectId: String,
        @RequestBody body: SaveProjectTemplateBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> =
        actionResponse(store.saveProjectAsTemplate(actorId(), projectId, body.name, body.description), session)

    @Operation(summary = "Создать шаблон проекта в пространстве", tags = ["Проекты"])
    @ApiResponse(responseCode = "200", description = "Результат операции", content = [Content(mediaType = "application/json")])
    @PostMapping("/workspaces/{workspaceId}/templates")
    fun createWorkspaceTemplate(
        @PathVariable workspaceId: String,
        @RequestBody body: SaveProjectTemplateBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> =
        actionResponse(store.createWorkspaceTemplate(actorId(), workspaceId, body.name, body.description, body.baseTemplateId), session)

    @Operation(summary = "Обновить конфигурацию шаблона проекта", tags = ["Проекты"])
    @ApiResponse(responseCode = "200", description = "Результат операции", content = [Content(mediaType = "application/json")])
    @PatchMapping("/workspaces/{workspaceId}/templates/{templateId}")
    fun updateWorkspaceTemplate(
        @PathVariable workspaceId: String,
        @PathVariable templateId: String,
        @RequestBody body: SaveProjectTemplateBody,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> =
        actionResponse(
            store.updateWorkspaceTemplate(
                actorId(), workspaceId, templateId, body.name, body.description,
                body.statuses, body.priorities, body.issueTypes, body.customFields, body.linkTypes
            ),
            session
        )

    @Operation(summary = "Удалить шаблон проекта из пространства", tags = ["Проекты"])
    @ApiResponse(responseCode = "200", description = "Результат операции", content = [Content(mediaType = "application/json")])
    @DeleteMapping("/workspaces/{workspaceId}/templates/{templateId}")
    fun deleteWorkspaceTemplate(
        @PathVariable workspaceId: String,
        @PathVariable templateId: String,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> =
        actionResponse(store.deleteWorkspaceTemplate(actorId(), workspaceId, templateId), session)

    @Operation(summary = "Изменить порядок проектов в пространстве", tags = ["Проекты"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiReorderProjectsRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiProjectsOrderActionResponse::class))]
    )
    @PostMapping("/workspaces/{workspaceId}/projects/reorder")
    fun reorderProjects(
        @PathVariable workspaceId: String,
        @RequestBody body: UiReorderProjectsRequest,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.reorderProjects(actorId(), workspaceId, body.projectIds)
        return actionResponse(res, session)
    }

    @Operation(summary = "Создать приглашение в пространство", tags = ["Учётные записи и доступ"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiCreateInvitationRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiInvitationActionResponse::class))]
    )
    @PostMapping("/workspaces/{workspaceId}/invitations")
    fun createInvitation(
        @PathVariable workspaceId: String,
        @RequestBody body: UiCreateInvitationRequest,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.createInvitation(actorId(), workspaceId, body.email, body.role, body.expiresInDays)
        return actionResponse(res, session)
    }

    @Operation(summary = "Отозвать приглашение в пространство", tags = ["Учётные записи и доступ"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiInvitationActionResponse::class))]
    )
    @PostMapping("/workspaces/{workspaceId}/invitations/{invitationId}/revoke")
    fun revokeInvitation(
        @PathVariable workspaceId: String,
        @PathVariable invitationId: String,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.revokeInvitation(actorId(), workspaceId, invitationId)
        return actionResponse(res, session)
    }

    @Operation(summary = "Просмотреть приглашение по токену", tags = ["Учётные записи и доступ"])
    @ApiResponse(
        responseCode = "200", description = "Информация о приглашении",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiInvitationDetailsResponse::class))]
    )
    @GetMapping("/invitations/{token}")
    fun getInvitation(@PathVariable token: String): ResponseEntity<Map<String, Any?>> {
        val res = store.getInvitationDetails(actorId(), token)
        if (!res.ok) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(mapOf("ok" to false, "error" to res.error))
        }
        return ResponseEntity.ok(mapOf("ok" to true, "data" to res.data))
    }

    @Operation(summary = "Принять приглашение по токену", tags = ["Учётные записи и доступ"])
    @ApiResponse(
        responseCode = "200", description = "Приглашение принято",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiWorkspaceActionResponse::class))]
    )
    @PostMapping("/invitations/{token}/accept")
    fun acceptInvitation(@PathVariable token: String, session: HttpSession): ResponseEntity<Map<String, Any?>> {
        val res = store.acceptInvitation(actorId(), token)
        if (res.ok && res.data != null) {
            session.setAttribute(attrWorkspaceId, res.data.id)
        }
        return actionResponse(res, session)
    }

    @Operation(summary = "Передать владение пространством другому участнику", tags = ["Сессия и пространства"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiTransferOwnershipRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Владение передано",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiWorkspaceActionResponse::class))]
    )
    @PostMapping("/workspaces/{workspaceId}/transfer-ownership")
    fun transferOwnership(
        @PathVariable workspaceId: String,
        @RequestBody body: UiTransferOwnershipRequest,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.transferWorkspaceOwnership(actorId(), workspaceId, body.newOwnerUserId)
        return actionResponse(res, session)
    }

    @Operation(summary = "Изменить роль участника пространства", tags = ["Учётные записи и доступ"])
    @OpenApiRequestBody(
        required = true,
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiRoleRequest::class))]
    )
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiEmptyActionResponse::class))]
    )
    @ApiResponse(
        responseCode = "400", description = "Запрос отклонён",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiErrorResponse::class))]
    )
    @PutMapping("/workspaces/{workspaceId}/members/{targetUserId}")
    fun updateWorkspaceMember(
        @PathVariable workspaceId: String,
        @PathVariable targetUserId: String,
        @RequestBody body: Map<String, String>,
        session: HttpSession
    ): ResponseEntity<Map<String, Any?>> {
        val res = store.setUserWorkspaceAccess(actorId(), workspaceId, targetUserId, body["role"].orEmpty())
        return actionResponse(res, session)
    }

    // --- Notifications ---
    @Operation(summary = "Отметить уведомление прочитанным", tags = ["Уведомления"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @PostMapping("/notifications/{id}/read")
    fun markRead(@PathVariable id: String, session: HttpSession): Map<String, Any?> {
        val uid = actorId()
        store.notifications.find { it.id == id && it.recipientId == uid }?.read = true
        store.persist()
        return mapOf("ok" to true, "state" to snapshot(session))
    }

    @Operation(summary = "Отметить все уведомления прочитанными", tags = ["Уведомления"])
    @ApiResponse(
        responseCode = "200", description = "Результат операции",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = UiStateActionResponse::class))]
    )
    @PostMapping("/notifications/read-all")
    fun markAllRead(session: HttpSession): Map<String, Any?> {
        val uid = actorId()
        store.notifications.filter { it.recipientId == uid }.forEach { it.read = true }
        store.persist()
        return mapOf("ok" to true, "state" to snapshot(session))
    }
}
