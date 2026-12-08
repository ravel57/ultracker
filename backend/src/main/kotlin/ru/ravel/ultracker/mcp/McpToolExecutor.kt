package ru.ravel.ultracker.mcp

import org.springframework.stereotype.Service
import ru.ravel.ultracker.access.service.IntegrationChange
import ru.ravel.ultracker.common.BadRequestException
import ru.ravel.ultracker.common.ConflictException
import ru.ravel.ultracker.web.IssueCreationRetries
import ru.ravel.ultracker.web.CustomFieldFilter
import ru.ravel.ultracker.web.IssueSearch
import ru.ravel.ultracker.web.IssueSearchCriteria
import ru.ravel.ultracker.web.UiIssue
import ru.ravel.ultracker.web.UiProject
import ru.ravel.ultracker.web.UiWorkspaceStore
import ru.ravel.ultracker.web.withVisibleHistory
import ru.ravel.ultracker.web.withVisibleTasks
import java.util.UUID

data class McpToolOutcome(
    val isError: Boolean,
    val payload: Any
)

@Service
class McpToolExecutor(
    private val store: UiWorkspaceStore,
    private val search: IssueSearch,
    private val retries: IssueCreationRetries
) {
    fun toolDefinitions(): List<Map<String, Any>> = listOf(
        toolDef(
            name = "list_workspaces",
            description = "Список рабочих пространств, доступных токену и пользователю.",
            properties = emptyMap()
        ),
        toolDef(
            name = "list_projects",
            description = "Список доступных проектов в разрешённых пространствах.",
            properties = mapOf(
                "workspaceId" to prop("string", "Опциональный ID рабочего пространства для фильтрации")
            )
        ),
        toolDef(
            name = "get_project_schema",
            description = "Получить конфигурацию проекта: статусы, приоритеты, типы задач и допустимые переходы workflow, пользовательские поля, типы связей и доступных исполнителей.",
            properties = mapOf(
                "projectId" to prop("string", "ID проекта"),
                "projectKey" to prop("string", "Ключ проекта (например, APP), если не передан projectId")
            )
        ),
        toolDef(
            name = "list_boards",
            description = "Список канбан-досок проекта со столбцами и ключами задач в каждом столбце.",
            properties = mapOf(
                "projectId" to prop("string", "ID проекта"),
                "projectKey" to prop("string", "Ключ проекта")
            )
        ),
        toolDef(
            name = "search_issues",
            description = "Поиск и фильтрация задач в пределах доступных пространств и проектов.",
            properties = mapOf(
                "q" to prop("string", "Текстовый запрос по ключу, заголовку, описанию или тегам"),
                "projectId" to prop("string", "Фильтр по ID проекта"),
                "projectKey" to prop("string", "Фильтр по ключу проекта"),
                "statusId" to prop("string", "Фильтр по ID статуса"),
                "priorityId" to prop("string", "Фильтр по ID приоритета"),
                "typeId" to prop("string", "Фильтр по ID типа задачи"),
                "assigneeId" to prop("string", "Фильтр по ID исполнителя"),
                "tag" to prop("string", "Точный тег"),
                "archivedOnly" to prop("boolean", "Только архивные задачи"),
                "fieldId" to prop("string", "Идентификатор пользовательского поля"),
                "fieldOperator" to prop("string", "Оператор eq, contains, lt, lte, gt, gte"),
                "fieldValue" to prop("string", "Значение поля, ID варианта или дата YYYY-MM-DD"),
                "includeArchived" to prop("boolean", "Включать архивные задачи (по умолчанию false)"),
                "limit" to prop("integer", "Максимум результатов (1..100, по умолчанию 30)"),
                "offset" to prop("integer", "Смещение для пагинации (по умолчанию 0)")
            )
        ),
        toolDef(
            name = "get_issue",
            description = "Прочитать полную карточку задачи по ключу (например, APP-1) или ID, включая поля, подзадачи, связи, комментарии и историю.",
            properties = mapOf(
                "issueKey" to prop("string", "Ключ задачи (например, APP-1)"),
                "issueId" to prop("string", "ID задачи")
            )
        ),
        toolDef(
            name = "create_issue",
            description = "Создать новую задачу в проекте. Проверяет обязательные поля и записывает источник MCP в историю.",
            properties = mapOf(
                "projectId" to prop("string", "ID проекта"),
                "projectKey" to prop("string", "Ключ проекта (если не передан projectId)"),
                "title" to prop("string", "Заголовок задачи"),
                "description" to prop("string", "Описание задачи"),
                "typeId" to prop("string", "ID типа задачи"),
                "priorityId" to prop("string", "ID приоритета"),
                "assigneeId" to prop("string", "ID исполнителя"),
                "requesterId" to prop("string", "ID инициатора с доступом к проекту"),
                "dueDate" to prop("string", "Срок выполнения в формате YYYY-MM-DD"),
                "parentId" to prop("string", "ID родительской задачи"),
                "tags" to mapOf("type" to "array", "items" to mapOf("type" to "string"), "description" to "Список тегов"),
                "customFields" to mapOf("type" to "object", "description" to "Карта пользовательских полей {fieldId: value}"),
                "idempotencyKey" to prop("string", "Ключ идемпотентности для безопасных повторов создания")
            ),
            required = listOf("title")
        ),
        toolDef(
            name = "update_issue",
            description = "Изменить поля существующей задачи (заголовок, описание, приоритет, тип, статус, исполнитель, срок, теги, родитель, архив, пользовательские поля).",
            properties = mapOf(
                "issueKey" to prop("string", "Ключ задачи"),
                "issueId" to prop("string", "ID задачи"),
                "title" to prop("string", "Новый заголовок"),
                "description" to prop("string", "Новое описание"),
                "statusId" to prop("string", "Новый ID статуса"),
                "priorityId" to prop("string", "Новый ID приоритета"),
                "typeId" to prop("string", "Новый ID типа"),
                "assigneeId" to prop("string", "ID исполнителя (пустая строка — снять)"),
                "requesterId" to prop("string", "ID нового инициатора с доступом к проекту"),
                "dueDate" to prop("string", "Срок YYYY-MM-DD (пустая строка — очистить)"),
                "parentId" to prop("string", "ID родителя (пустая строка — отвязать)"),
                "archived" to prop("boolean", "Флаг архивации"),
                "tags" to mapOf("type" to "array", "items" to mapOf("type" to "string"), "description" to "Новый список тегов"),
                "customFields" to mapOf("type" to "object", "description" to "Обновляемые пользовательские поля {fieldId: value}")
            )
        ),
        toolDef(
            name = "transition_issue",
            description = "Перевести задачу в другой статус по правилам workflow. При нехватке обязательных полей возвращает missingFields.",
            properties = mapOf(
                "issueKey" to prop("string", "Ключ задачи"),
                "issueId" to prop("string", "ID задачи"),
                "toStatusId" to prop("string", "Целевой ID статуса"),
                "assigneeId" to prop("string", "Опционально заполнить исполнителя при переходе"),
                "dueDate" to prop("string", "Опциональный срок YYYY-MM-DD"),
                "description" to prop("string", "Опциональное описание"),
                "customFields" to mapOf("type" to "object", "description" to "Опциональные пользовательские поля для удовлетворения правил перехода")
            ),
            required = listOf("toStatusId")
        ),
        toolDef(
            name = "delete_issue",
            description = "Удалить задачу из проекта.",
            properties = mapOf(
                "issueKey" to prop("string", "Ключ задачи"),
                "issueId" to prop("string", "ID задачи")
            )
        ),
        toolDef(
            name = "add_comment",
            description = "Добавить комментарий к задаче (поддерживаются @упоминания).",
            properties = mapOf(
                "issueKey" to prop("string", "Ключ задачи"),
                "issueId" to prop("string", "ID задачи"),
                "text" to prop("string", "Текст комментария"),
                "replyToId" to prop("string", "Опциональный ID родительского комментария")
            ),
            required = listOf("text")
        ),
        toolDef(
            name = "create_issue_link",
            description = "Создать связь между двумя задачами в пределах доступного пространства.",
            properties = mapOf(
                "sourceIssueKey" to prop("string", "Ключ исходной задачи"),
                "sourceIssueId" to prop("string", "ID исходной задачи"),
                "targetIssueKey" to prop("string", "Ключ целевой задачи"),
                "targetIssueId" to prop("string", "ID целевой задачи"),
                "linkTypeId" to prop("string", "ID типа связи (например, lt-blocks, lt-relates, lt-duplicates)")
            ),
            required = listOf("linkTypeId")
        ),
        toolDef(
            name = "delete_issue_link",
            description = "Удалить связь между задачами по ID связи.",
            properties = mapOf(
                "linkId" to prop("string", "ID связи")
            ),
            required = listOf("linkId")
        ),
        toolDef(
            name = "list_canvases",
            description = "Список интерактивных холстов проекта с узлами и связями.",
            properties = mapOf(
                "projectId" to prop("string", "ID проекта"),
                "projectKey" to prop("string", "Ключ проекта")
            )
        )
    )

    fun executeTool(ctx: McpAuthContext, name: String, args: Map<String, Any?>, requestKey: String? = null): McpToolOutcome {
        return try {
            when (name) {
                "list_workspaces" -> handleListWorkspaces(ctx)
                "list_projects" -> handleListProjects(ctx, args)
                "get_project_schema" -> handleGetProjectSchema(ctx, args)
                "list_boards" -> handleListBoards(ctx, args)
                "search_issues" -> handleSearchIssues(ctx, args)
                "get_issue" -> handleGetIssue(ctx, args)
                "create_issue" -> handleCreateIssue(ctx, args, requestKey)
                "update_issue" -> handleUpdateIssue(ctx, args)
                "transition_issue" -> handleTransitionIssue(ctx, args)
                "delete_issue" -> handleDeleteIssue(ctx, args)
                "add_comment" -> handleAddComment(ctx, args)
                "create_issue_link" -> handleCreateIssueLink(ctx, args)
                "delete_issue_link" -> handleDeleteIssueLink(ctx, args)
                "list_canvases" -> handleListCanvases(ctx, args)
                else -> McpToolOutcome(true, mapOf("ok" to false, "error" to "Неизвестный инструмент MCP: $name"))
            }
        } catch (ex: McpAuthException) {
            McpToolOutcome(true, mapOf("ok" to false, "error" to ex.message, "status" to ex.statusCode))
        } catch (ex: BadRequestException) {
            McpToolOutcome(true, mapOf("ok" to false, "error" to ex.message, "status" to 400))
        } catch (ex: ConflictException) {
            McpToolOutcome(true, mapOf("ok" to false, "error" to ex.message, "status" to 409))
        } catch (_: Exception) {
            McpToolOutcome(true, mapOf("ok" to false, "error" to "Внутренняя ошибка выполнения инструмента."))
        }
    }

    fun listResources(ctx: McpAuthContext): List<Map<String, Any>> {
        if (!ctx.hasAnyScope("issues:read", "boards:read", "search:read")) return emptyList()
        val resources = mutableListOf<Map<String, Any>>()
        accessibleWorkspaces(ctx).forEach { ws ->
            resources += mapOf(
                "uri" to "ultracker://workspaces/${ws.id}",
                "name" to "Workspace: ${ws.name}",
                "description" to "Рабочее пространство ${ws.name} (${ws.slug})",
                "mimeType" to "application/json"
            )
        }
        accessibleProjects(ctx).forEach { p ->
            resources += mapOf(
                "uri" to "ultracker://projects/${p.id}/schema",
                "name" to "Project Schema: ${p.key} (${p.name})",
                "description" to "Статусы, типы, workflow и поля проекта ${p.key}",
                "mimeType" to "application/json"
            )
        }
        return resources
    }

    fun readResource(ctx: McpAuthContext, uri: String): McpToolOutcome {
        return try {
            ctx.requireAnyScope("issues:read", "boards:read", "search:read")
            when {
                uri.startsWith("ultracker://workspaces/") -> {
                    val wsId = uri.removePrefix("ultracker://workspaces/")
                    val ws = accessibleWorkspaces(ctx).find { it.id == wsId }
                        ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Пространство не найдено или недоступно."))
                    val projs = accessibleProjects(ctx, ws.id).map { mapOf("id" to it.id, "key" to it.key, "name" to it.name, "isPrivate" to it.isPrivate) }
                    McpToolOutcome(false, mapOf("id" to ws.id, "name" to ws.name, "slug" to ws.slug, "projects" to projs))
                }
                uri.startsWith("ultracker://projects/") && uri.endsWith("/schema") -> {
                    val projId = uri.removePrefix("ultracker://projects/").removeSuffix("/schema")
                    handleGetProjectSchema(ctx, mapOf("projectId" to projId))
                }
                uri.startsWith("ultracker://issues/") -> {
                    val key = uri.removePrefix("ultracker://issues/")
                    handleGetIssue(ctx, mapOf("issueKey" to key))
                }
                else -> McpToolOutcome(true, mapOf("ok" to false, "error" to "Неизвестный URI ресурса: $uri"))
            }
        } catch (ex: McpAuthException) {
            McpToolOutcome(true, mapOf("ok" to false, "error" to ex.message))
        }
    }

    // --- Tool Handlers ---

    private fun handleListWorkspaces(ctx: McpAuthContext): McpToolOutcome {
        ctx.requireAnyScope("issues:read", "boards:read", "search:read")
        val items = accessibleWorkspaces(ctx).map { ws ->
            mapOf(
                "id" to ws.id,
                "name" to ws.name,
                "slug" to ws.slug,
                "role" to store.getWorkspaceRole(ctx.actorId, ws.id)
            )
        }
        return McpToolOutcome(false, mapOf("workspaces" to items))
    }

    private fun handleListProjects(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("issues:read", "boards:read", "search:read")
        val wsFilter = str(args, "workspaceId")
        if (wsFilter != null && !ctx.isWorkspaceAllowed(wsFilter)) {
            throw McpAuthException(403, "Токен не имеет доступа к пространству $wsFilter.")
        }
        val items = accessibleProjects(ctx, wsFilter).map { p ->
            mapOf(
                "id" to p.id,
                "workspaceId" to p.workspaceId,
                "key" to p.key,
                "name" to p.name,
                "description" to p.description,
                "isPrivate" to p.isPrivate,
                "role" to store.getProjectRole(ctx.actorId, p.id)
            )
        }
        return McpToolOutcome(false, mapOf("projects" to items))
    }

    private fun handleGetProjectSchema(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("issues:read", "boards:read", "search:read")
        val project = resolveAccessibleProject(ctx, args)
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Проект не найден или недоступен для данного токена."))
        val assignees = store.assignableUsers(project.id).map { u ->
            mapOf("id" to u.id, "handle" to u.handle, "name" to u.name, "email" to u.email)
        }
        return McpToolOutcome(
            false,
            mapOf(
                "id" to project.id,
                "workspaceId" to project.workspaceId,
                "key" to project.key,
                "name" to project.name,
                "description" to project.description,
                "isPrivate" to project.isPrivate,
                "statuses" to project.statuses,
                "priorities" to project.priorities,
                "issueTypes" to project.issueTypes,
                "customFields" to project.customFields,
                "linkTypes" to project.linkTypes,
                "assignableUsers" to assignees
            )
        )
    }

    private fun handleListBoards(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("boards:read", "issues:read")
        val project = resolveAccessibleProject(ctx, args)
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Проект не найден или недоступен."))
        val items = store.projectBoards(project.id).map { b ->
            mapOf(
                "id" to b.id,
                "name" to b.name,
                "groupBy" to b.groupBy,
                "sortBy" to b.sortBy,
                "columns" to b.columns.map { col ->
                    mapOf(
                        "id" to col.id,
                        "title" to col.title,
                        "value" to col.value,
                        "issues" to store.getColumnIssues(ctx.actorId, b, col).map { iss ->
                            mapOf("id" to iss.id, "key" to iss.key, "title" to iss.title, "priorityId" to iss.priorityId, "assigneeId" to iss.assigneeId)
                        }
                    )
                }
            )
        }
        return McpToolOutcome(false, mapOf("projectKey" to project.key, "boards" to items))
    }

    private fun handleSearchIssues(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome = synchronized(store) {
        ctx.requireAnyScope("search:read", "issues:read")
        val q = str(args, "q")
        val projId = str(args, "projectId")
        val projKey = str(args, "projectKey")
        val statusId = str(args, "statusId")
        val priorityId = str(args, "priorityId")
        val typeId = str(args, "typeId")
        val assigneeId = str(args, "assigneeId")
        val includeArchived = args["includeArchived"] == true
        val limit = ((args["limit"] as? Number)?.toInt() ?: 30).coerceIn(1, 100)
        val offset = ((args["offset"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)

        val allowedProjects = accessibleProjects(ctx)
        val projectById = allowedProjects.associateBy { it.id }

        val targetProjectId = when {
            projId != null -> projId
            projKey != null -> allowedProjects.singleOrNull { it.key.equals(projKey, ignoreCase = true) }?.id ?: "__missing__"
            else -> null
        }

        val fieldFilter = CustomFieldFilter.fromParameters(str(args, "fieldId"), str(args, "fieldOperator"), args["fieldValue"]?.toString())
        val criteria = IssueSearchCriteria(q, statusId, priorityId, typeId, assigneeId, includeArchived, fieldFilter, str(args, "tag"), args["archivedOnly"] == true)
        val projectIds = allowedProjects.filter { targetProjectId == null || it.id == targetProjectId }.map { UUID.fromString(it.id) }
        val found = search.find(projectIds, criteria, offset.toLong(), limit, newestFirst = true)
        val visible = store.issues.associateBy { it.id }
        val page = found.ids.mapNotNull { visible[it] }.map { iss ->
            val p = projectById[iss.projectId]
            mapOf(
                "id" to iss.id,
                "key" to iss.key,
                "projectId" to iss.projectId,
                "projectKey" to p?.key,
                "title" to iss.title,
                "statusId" to iss.statusId,
                "statusName" to p?.statuses?.find { it.id == iss.statusId }?.name,
                "priorityId" to iss.priorityId,
                "priorityName" to p?.priorities?.find { it.id == iss.priorityId }?.name,
                "typeId" to iss.typeId,
                "typeName" to p?.issueTypes?.find { it.id == iss.typeId }?.name,
                "assigneeId" to iss.assigneeId,
                "assigneeName" to store.getUser(iss.assigneeId)?.name,
                "dueDate" to iss.dueDate,
                "tags" to iss.tags,
                "archived" to iss.archived,
                "updatedAt" to iss.updatedAt
            )
        }

        McpToolOutcome(
            false,
            mapOf(
                "total" to found.total,
                "offset" to offset,
                "limit" to limit,
                "issues" to page
            )
        )
    }

    private fun handleGetIssue(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("issues:read")
        val issue = resolveAccessibleIssue(ctx, args, "issueId", "issueKey")
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Задача не найдена или недоступна."))
        val project = store.getProject(issue.projectId)!!
        val allowedProjectIds = accessibleProjects(ctx).map { it.id }.toSet()

        val subtasks = store.issues.filter { it.parentId == issue.id && it.projectId in allowedProjectIds }.map {
            mapOf("id" to it.id, "key" to it.key, "title" to it.title, "statusId" to it.statusId)
        }
        val visibleLinks = store.links
            .filter { it.sourceIssueId == issue.id || it.targetIssueId == issue.id }
            .mapNotNull { lnk ->
                val otherId = if (lnk.sourceIssueId == issue.id) lnk.targetIssueId else lnk.sourceIssueId
                val other = store.getIssueById(otherId) ?: return@mapNotNull null
                if (other.projectId !in allowedProjectIds) return@mapNotNull null
                val lt = project.linkTypes.find { it.id == lnk.linkTypeId }
                mapOf(
                    "id" to lnk.id,
                    "linkTypeId" to lnk.linkTypeId,
                    "relation" to if (lnk.sourceIssueId == issue.id) (lt?.forwardLabel ?: lnk.linkTypeId) else (lt?.inverseLabel ?: lnk.linkTypeId),
                    "issueId" to other.id,
                    "issueKey" to other.key,
                    "issueTitle" to other.title
                )
            }

        return McpToolOutcome(
            false,
            mapOf(
                "issue" to issue.withVisibleHistory { id -> store.getIssueById(id)?.projectId in allowedProjectIds },
                "projectKey" to project.key,
                "subtasks" to subtasks,
                "links" to visibleLinks
            )
        )
    }

    private fun handleCreateIssue(ctx: McpAuthContext, args: Map<String, Any?>, requestKey: String?): McpToolOutcome = synchronized(store) {
        ctx.requireAnyScope("issues:write")
        val project = resolveAccessibleProject(ctx, args)
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Проект не найден или недоступен."))

        val explicitKey = args["idempotencyKey"]?.let {
            it as? String ?: throw BadRequestException("Ключ идемпотентности должен быть строкой.")
        }
        val retry = retries.request(explicitKey ?: requestKey, args - setOf("projectId", "projectKey", "idempotencyKey"))

        val tags = (args["tags"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
        @Suppress("UNCHECKED_CAST")
        val customFields = (args["customFields"] as? Map<String, Any?>).orEmpty()

        val res = store.createIssue(
            actorId = ctx.actorId,
            source = "MCP",
            projectId = project.id,
            title = str(args, "title").orEmpty(),
            description = str(args, "description").orEmpty(),
            typeId = str(args, "typeId"),
            priorityId = str(args, "priorityId"),
            assigneeId = str(args, "assigneeId"),
            requesterId = str(args, "requesterId"),
            dueDate = str(args, "dueDate"),
            tags = tags,
            parentId = str(args, "parentId"),
            customFields = customFields,
            integrationId = ctx.tokenId,
            retry = retry
        )
        if (!res.ok || res.data == null) {
            return McpToolOutcome(true, mapOf("ok" to false, "error" to res.error, "missingFields" to res.missingFields))
        }
        McpToolOutcome(false, buildMap {
            put("ok", true)
            if (res.replayed) put("idempotentReplay", true)
            put("issue", visibleIssue(ctx, res.data))
        })
    }

    private fun handleUpdateIssue(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("issues:write")
        val issue = resolveAccessibleIssue(ctx, args, "issueId", "issueKey")
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Задача не найдена или недоступна."))

        val patch = mutableMapOf<String, Any?>()
        listOf("title", "description", "typeId", "statusId", "priorityId", "assigneeId", "requesterId", "dueDate", "parentId", "archived", "tags").forEach { key ->
            if (args.containsKey(key)) patch[key] = args[key]
        }
        @Suppress("UNCHECKED_CAST")
        val cfPatch = (args["customFields"] as? Map<String, Any?>).orEmpty()

        val res = store.updateIssue(ctx.actorId, "MCP", issue.id, patch, cfPatch, integrationId = ctx.tokenId)
        if (!res.ok) {
            return McpToolOutcome(true, mapOf("ok" to false, "error" to res.error, "missingFields" to res.missingFields))
        }
        return McpToolOutcome(false, mapOf("ok" to true, "issue" to res.data?.let { visibleIssue(ctx, it) }))
    }

    private fun handleTransitionIssue(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("issues:write")
        val issue = resolveAccessibleIssue(ctx, args, "issueId", "issueKey")
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Задача не найдена или недоступна."))
        val toStatusId = str(args, "toStatusId")
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Укажите toStatusId."))

        val patch = mutableMapOf<String, Any?>("statusId" to toStatusId)
        for (field in listOf("assigneeId", "dueDate", "description")) {
            if (args.containsKey(field)) patch[field] = args[field]
        }
        @Suppress("UNCHECKED_CAST")
        val cfPatch = (args["customFields"] as? Map<String, Any?>).orEmpty()

        val res = store.updateIssue(
            ctx.actorId, "MCP", issue.id, patch, cfPatch, integrationId = ctx.tokenId, auditAction = "transition_issue"
        )
        if (!res.ok) {
            return McpToolOutcome(true, mapOf("ok" to false, "error" to res.error, "missingFields" to res.missingFields))
        }
        return McpToolOutcome(false, mapOf("ok" to true, "issue" to res.data?.let { visibleIssue(ctx, it) }))
    }

    private fun handleDeleteIssue(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("issues:write")
        val issue = resolveAccessibleIssue(ctx, args, "issueId", "issueKey")
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Задача не найдена или недоступна."))
        val res = store.deleteIssue(ctx.actorId, issue.id, ctx.change("delete_issue", "issue", issue.id))
        if (!res.ok) return McpToolOutcome(true, mapOf("ok" to false, "error" to res.error))
        return McpToolOutcome(false, mapOf("ok" to true, "deletedKey" to issue.key))
    }

    private fun handleAddComment(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("comments:write")
        val issue = resolveAccessibleIssue(ctx, args, "issueId", "issueKey")
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Задача не найдена или недоступна."))
        val text = str(args, "text").orEmpty()
        val res = store.addComment(ctx.actorId, issue.id, text, str(args, "replyToId"), ctx.change("add_comment", "issue", issue.id))
        if (!res.ok) return McpToolOutcome(true, mapOf("ok" to false, "error" to res.error))
        return McpToolOutcome(false, mapOf("ok" to true, "issueKey" to issue.key, "comment" to issue.comments.lastOrNull()))
    }

    private fun handleCreateIssueLink(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("links:write")
        val src = resolveAccessibleIssue(ctx, args, "sourceIssueId", "sourceIssueKey")
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Исходная задача не найдена или недоступна."))
        val tgt = resolveAccessibleIssue(ctx, args, "targetIssueId", "targetIssueKey")
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Целевая задача не найдена или недоступна."))
        val linkTypeId = str(args, "linkTypeId")
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Укажите linkTypeId."))

        val res = store.createLink(ctx.actorId, "MCP", src.id, tgt.id, linkTypeId, ctx.change("create_link", "issue", src.id))
        if (!res.ok) return McpToolOutcome(true, mapOf("ok" to false, "error" to res.error))
        return McpToolOutcome(false, mapOf("ok" to true, "link" to res.data))
    }

    private fun handleDeleteIssueLink(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("links:write")
        val linkId = str(args, "linkId")
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Укажите linkId."))
        val result = store.deleteVisibleLink(ctx.actorId, linkId, ctx.allowedWorkspaceIds, ctx.change("delete_link", "link", linkId), ctx.allowedProjectIds)
        if (!result.ok) return McpToolOutcome(true, mapOf("ok" to false, "error" to result.error))
        return McpToolOutcome(false, mapOf("ok" to true, "deletedLinkId" to linkId))
    }

    private fun handleListCanvases(ctx: McpAuthContext, args: Map<String, Any?>): McpToolOutcome {
        ctx.requireAnyScope("boards:read", "issues:read")
        val project = resolveAccessibleProject(ctx, args)
            ?: return McpToolOutcome(true, mapOf("ok" to false, "error" to "Проект не найден или недоступен."))
        val projectIds = accessibleProjects(ctx).mapTo(mutableSetOf(), UiProject::id)
        val canvases = store.projectCanvases(project.id).map { canvas ->
            canvas.withVisibleTasks { id -> store.getIssueById(id)?.projectId in projectIds }
        }
        return McpToolOutcome(false, mapOf("projectKey" to project.key, "canvases" to canvases))
    }

    // --- Access Helpers ---

    private fun accessibleWorkspaces(ctx: McpAuthContext) =
        store.accessibleWorkspaces(ctx.actorId).filter { ctx.isWorkspaceAllowed(it.id) }

    private fun accessibleProjects(ctx: McpAuthContext, workspaceFilter: String? = null): List<UiProject> =
        store.projects.filter { p ->
            ctx.isWorkspaceAllowed(p.workspaceId) && ctx.isProjectAllowed(p.id) &&
                (workspaceFilter == null || p.workspaceId == workspaceFilter) &&
                store.canAccessProject(ctx.actorId, p.id)
        }

    private fun resolveAccessibleProject(ctx: McpAuthContext, args: Map<String, Any?>): UiProject? {
        val pid = str(args, "projectId")
        val pkey = str(args, "projectKey")
        val allowed = accessibleProjects(ctx)
        return when {
            pid != null -> allowed.find { it.id == pid }
            pkey != null -> allowed.find { it.key.equals(pkey, ignoreCase = true) }
            allowed.size == 1 -> allowed.first()
            else -> null
        }
    }

    private fun resolveAccessibleIssue(
        ctx: McpAuthContext,
        args: Map<String, Any?>,
        idField: String,
        keyField: String
    ): UiIssue? {
        val id = str(args, idField)
        val key = str(args, keyField)
        val found = when {
            id != null -> store.getIssueById(id)
            key != null -> store.issues.singleOrNull { candidate ->
                candidate.key.equals(key, ignoreCase = true) &&
                    ctx.isWorkspaceAllowed(candidate.workspaceId) && ctx.isProjectAllowed(candidate.projectId) &&
                    store.canAccessProject(ctx.actorId, candidate.projectId)
            }
            else -> null
        } ?: return null
        if (!ctx.isWorkspaceAllowed(found.workspaceId) || !ctx.isProjectAllowed(found.projectId) || !store.canAccessProject(ctx.actorId, found.projectId)) {
            return null
        }
        return found
    }

    private fun McpAuthContext.change(action: String, targetType: String, targetId: String) =
        IntegrationChange(actorId, "MCP", tokenId, action, targetType, targetId)

    private fun visibleIssue(ctx: McpAuthContext, issue: UiIssue): UiIssue =
        issue.withVisibleHistory { id ->
            store.getIssueById(id)?.let { related ->
                ctx.isWorkspaceAllowed(related.workspaceId) && ctx.isProjectAllowed(related.projectId) && store.canAccessProject(ctx.actorId, related.projectId)
            } == true
        }

    private fun str(args: Map<String, Any?>, key: String): String? =
        args[key]?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    private fun prop(type: String, description: String): Map<String, String> =
        mapOf("type" to type, "description" to description)

    private fun toolDef(
        name: String,
        description: String,
        properties: Map<String, Any>,
        required: List<String> = emptyList()
    ): Map<String, Any> = mapOf(
        "name" to name,
        "description" to description,
        "inputSchema" to mapOf(
            "type" to "object",
            "properties" to properties,
            "required" to required
        )
    )
}
