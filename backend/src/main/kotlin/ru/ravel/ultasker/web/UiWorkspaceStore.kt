package ru.ravel.ultasker.web

import jakarta.annotation.PostConstruct
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.stereotype.Service
import ru.ravel.ultasker.access.api.ReplaceChecklistsRequest
import ru.ravel.ultasker.common.BadRequestException
import ru.ravel.ultasker.common.ConflictException
import ru.ravel.ultasker.common.ForbiddenException
import ru.ravel.ultasker.common.NotFoundException
import ru.ravel.ultasker.access.security.REST_TOKEN_AUDIENCE
import ru.ravel.ultasker.access.service.IntegrationChange
import java.net.URI
import java.security.MessageDigest
import java.time.LocalDate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Service
class UiWorkspaceStore(
    private val persistence: UiPersistenceService,
    private val creationRetries: IssueCreationRetries,
    private val events: ApplicationEventPublisher,
    @Value("\${ultasker.jwt.secret:ultasker-local-dev-jwt-signing-secret-change-in-prod-2026}")
    jwtSecretRaw: String,
    @Value("\${ultasker.mcp.audience:https://mcp.ultasker.local/streamable-http}")
    val mcpAudience: String
) {

    private val passwordEncoder = BCryptPasswordEncoder()
    val jwtSigningSecret: ByteArray = MessageDigest.getInstance("SHA-256")
        .digest(jwtSecretRaw.toByteArray(Charsets.UTF_8))

    val users = mutableListOf<UiUser>()
    val workspaces = mutableListOf<UiWorkspace>()
    val projects = mutableListOf<UiProject>()
    val issues = mutableListOf<UiIssue>()
    val links = mutableListOf<UiIssueLink>()
    val boards = mutableListOf<UiBoard>()
    val canvases = mutableListOf<UiCanvas>()
    val notifications = mutableListOf<UiNotification>()
    val tokens = mutableListOf<UiToken>()
    val invitations = mutableListOf<UiInvitation>()

    private val systemLabels = mapOf(
        "title" to "Заголовок",
        "description" to "Описание",
        "typeId" to "Тип",
        "statusId" to "Статус",
        "priorityId" to "Приоритет",
        "assigneeId" to "Исполнитель",
        "requesterId" to "Инициатор",
        "dueDate" to "Срок",
        "tags" to "Теги",
        "parentId" to "Родитель",
        "archived" to "Архив",
        "cardColor" to "Цвет карточки"
    )

    private fun normalizeCardColor(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return if (Regex("^#[0-9a-fA-F]{6}$").matches(trimmed)) trimmed.lowercase() else null
    }

    private fun uid(prefix: String) = "$prefix-${UUID.randomUUID().toString().take(8)}"
    private fun uuidStr() = UUID.randomUUID().toString()
    private fun nowIso() = Instant.now().toString()

    @PostConstruct
    fun initFromDb() {
        reloadFromDb()
    }

    @Synchronized
    fun reloadFromDb() {
        val loaded = persistence.loadAll(
            defaultTemplatesProvider = { defaultTemplates() },
            defaultProjectConfigProvider = {
                ProjectConfigPayload(
                    statuses = baseStatuses(),
                    priorities = basePriorities(),
                    issueTypes = baseIssueTypes(),
                    customFields = baseCustomFields(),
                    linkTypes = baseLinkTypes()
                )
            }
        )
        users.clear(); users += loaded.users
        workspaces.clear(); workspaces += loaded.workspaces
        projects.clear(); projects += loaded.projects
        issues.clear(); issues += loaded.issues
        links.clear(); links += loaded.links
        boards.clear(); boards += loaded.boards
        canvases.clear(); canvases += loaded.canvases
        notifications.clear(); notifications += loaded.notifications
        tokens.clear(); tokens += loaded.tokens
        invitations.clear(); invitations += loaded.invitations
        projects.forEach { syncDynamicBoardsForProject(it.id) }
    }

    @Synchronized
    fun persist(auditChange: IntegrationChange? = null, receipt: IssueCreateReceipt? = null) {
        persistence.saveAll(
            users = users,
            workspaces = workspaces,
            projects = projects,
            issues = issues,
            links = links,
            boards = boards,
            canvases = canvases,
            notifications = notifications,
            tokens = tokens,
            invitations = invitations,
            auditChange = auditChange,
            receipt = receipt
        )
        events.publishEvent(UiStateChanged())
    }

    @Synchronized
    fun <T> refreshAfterExternalMutation(mutation: () -> T): T {
        val result = mutation()
        reloadFromDb()
        events.publishEvent(UiStateChanged())
        return result
    }

    fun needsInitialSetup(): Boolean = users.isEmpty()

    @Synchronized
    fun clearAll() {
        users.clear()
        workspaces.clear()
        projects.clear()
        issues.clear()
        links.clear()
        boards.clear()
        canvases.clear()
        notifications.clear()
        tokens.clear()
        invitations.clear()
        persistence.clearAllInDb()
    }

    private fun defaultTemplates(): MutableList<UiProjectTemplate> = mutableListOf(
        UiProjectTemplate(
            id = "tpl-software",
            name = "Разработка ПО",
            description = "Эпики, стори, задачи, баги, подзадачи, 4 статуса и рабочие переходы.",
            statuses = baseStatuses(),
            priorities = basePriorities(),
            issueTypes = baseIssueTypes(),
            customFields = baseCustomFields(),
            linkTypes = baseLinkTypes()
        ),
        UiProjectTemplate(
            id = "tpl-simple",
            name = "Простой канбан",
            description = "Упрощённый набор: 3 статуса, задачи и баги.",
            statuses = baseStatuses().filter { it.id != "st-review" },
            priorities = basePriorities().filter { it.id != "pr-critical" },
            issueTypes = baseIssueTypes().filter { it.id in setOf("type-task", "type-bug", "type-subtask") },
            customFields = listOf(baseCustomFields().first()),
            linkTypes = baseLinkTypes()
        )
    )

    @Synchronized
    fun bootstrapFirstAdmin(
        name: String,
        handle: String,
        email: String,
        rawPassword: String,
        workspaceName: String
    ): UiActionResult<UiUser> {
        if (users.isNotEmpty()) {
            return UiActionResult(false, error = "Система уже инициализирована.")
        }
        val cleanName = name.trim()
        val cleanHandle = handle.trim().lowercase().replace(Regex("[^a-z0-9_.-]"), "")
        val cleanEmail = email.trim().lowercase()
        val cleanWsName = workspaceName.trim().ifBlank { "Основное пространство" }

        if (cleanName.isBlank()) return UiActionResult(false, error = "Укажите имя пользователя.")
        if (cleanHandle.length < 2) return UiActionResult(false, error = "Логин должен содержать минимум 2 латинских символа.")
        if (!cleanEmail.contains("@")) return UiActionResult(false, error = "Укажите корректный email.")
        if (rawPassword.length < 4) return UiActionResult(false, error = "Пароль должен быть не короче 4 символов.")

        val owner = UiUser(
            id = uuidStr(),
            name = cleanName,
            handle = cleanHandle,
            email = cleanEmail,
            initials = computeInitials(cleanName),
            title = "Владелец",
            passwordHash = passwordEncoder.encode(rawPassword)!!,
            enabled = true
        )
        users += owner

        val slugBase = cleanWsName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim("-".first()).ifBlank { "workspace" }
        val ws = UiWorkspace(
            id = uuidStr(),
            name = cleanWsName,
            slug = slugBase,
            ownerId = owner.id,
            members = mutableListOf(UiWorkspaceMember(owner.id, "workspace_owner")),
            templates = defaultTemplates()
        )
        workspaces += ws
        persist()
        return UiActionResult(true, data = owner)
    }

    @Synchronized
    fun createWorkspace(actorId: String, name: String): UiActionResult<UiWorkspace> {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return UiActionResult(false, error = "Укажите название пространства.")
        val baseSlug = cleanName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim("-".first()).ifBlank { "workspace" }
        var slug = baseSlug
        var suffix = 2
        while (workspaces.any { it.slug == slug }) {
            slug = "$baseSlug-$suffix"
            suffix++
        }
        val ws = UiWorkspace(
            id = uuidStr(),
            name = cleanName,
            slug = slug,
            ownerId = actorId,
            members = mutableListOf(UiWorkspaceMember(actorId, "workspace_owner")),
            templates = defaultTemplates()
        )
        workspaces += ws
        persist()
        return UiActionResult(true, data = ws)
    }

    @Synchronized
    fun updateWorkspace(actorId: String, workspaceId: String, name: String): UiActionResult<UiWorkspace> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Недостаточно прав для редактирования пространства.")
        }
        val ws = getWorkspace(workspaceId) ?: return UiActionResult(false, error = "Пространство не найдено.")
        val cleanName = name.trim()
        if (cleanName.isBlank()) return UiActionResult(false, error = "Укажите название пространства.")
        ws.name = cleanName
        val baseSlug = cleanName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { ws.slug }
        var slug = baseSlug
        var suffix = 2
        while (workspaces.any { it.id != ws.id && it.slug == slug }) {
            slug = "$baseSlug-$suffix"
            suffix++
        }
        ws.slug = slug
        persist()
        return UiActionResult(true, data = ws)
    }

    @Synchronized
    fun updateProject(
        actorId: String,
        projectId: String,
        name: String?,
        description: String?,
        isPrivate: Boolean?,
        slug: String? = null
    ): UiActionResult<UiProject> {
        val proj = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) {
            return UiActionResult(false, error = "Недостаточно прав для редактирования проекта.")
        }
        if (name != null) {
            val clean = name.trim()
            if (clean.isBlank()) return UiActionResult(false, error = "Название проекта не может быть пустым.")
            proj.name = clean
        }
        if (description != null) proj.description = description.trim()
        if (isPrivate != null) proj.isPrivate = isPrivate
        if (slug != null) {
            val cleanSlug = transliterateSlug(slug)
            if (cleanSlug.isBlank()) {
                return UiActionResult(false, error = "Укажите корректный slug проекта (латиница, цифры, дефис).")
            }
            if (projects.any { it.id != proj.id && it.slug == cleanSlug }) {
                return UiActionResult(false, error = "Slug «$cleanSlug» уже используется другим проектом.")
            }
            proj.slug = cleanSlug
        }
        persist()
        return UiActionResult(true, data = proj)
    }

    @Synchronized
    fun reorderProjects(
        actorId: String,
        workspaceId: String,
        projectIds: List<String>
    ): UiActionResult<List<UiProject>> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Нужны права администратора пространства.")
        }
        val wsProjects = projects.filter { it.workspaceId == workspaceId }
        val byId = wsProjects.associateBy { it.id }
        if (projectIds.size != wsProjects.size || projectIds.toSet() != byId.keys) {
            return UiActionResult(false, error = "Список проектов изменился. Обновите страницу и повторите.")
        }
        val ordered = projectIds.mapIndexed { idx, id ->
            byId.getValue(id).also { it.sortOrder = idx }
        }
        val others = projects.filter { it.workspaceId != workspaceId }
        projects.clear()
        projects += others
        projects += ordered
        persist()
        return UiActionResult(true, data = ordered)
    }

    @Synchronized
    fun updateIssueDefaults(actorId: String, projectId: String, typeId: String?, priorityId: String?): UiActionResult<UiProject> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Недостаточно прав администратора проекта.")
        if (typeId != null && project.issueTypes.none { it.id == typeId && !it.archived }) {
            return UiActionResult(false, error = "Выберите активный тип задачи.")
        }
        if (priorityId != null && project.priorities.none { it.id == priorityId && !it.archived }) {
            return UiActionResult(false, error = "Выберите активный приоритет.")
        }
        project.defaultTypeId = typeId
        project.defaultPriorityId = priorityId
        persist()
        return UiActionResult(true, data = project)
    }

    @Synchronized
    fun updateProjectOrder(
        actorId: String,
        projectId: String,
        kind: UiProjectOrder,
        itemIds: List<String>,
        typeId: String?
    ): UiActionResult<UiProject> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        val allowed = if (kind == UiProjectOrder.CANVASES) canEditProject(actorId, projectId) else canAdminProject(actorId, projectId)
        if (!allowed) return UiActionResult(false, error = "Недостаточно прав для изменения порядка.")
        val updated = when (kind) {
            UiProjectOrder.FIELDS -> project.customFields.applyOrder(itemIds, UiCustomField::id)
            UiProjectOrder.STATUSES -> project.statuses.applyOrder(itemIds, UiStatus::id)
            UiProjectOrder.PRIORITIES -> project.priorities.applyOrder(itemIds, UiPriority::id)
            UiProjectOrder.TYPES -> project.issueTypes.applyOrder(itemIds, UiIssueType::id)
            UiProjectOrder.TRANSITIONS -> {
                val type = project.issueTypes.find { it.id == typeId }
                    ?: return UiActionResult(false, error = "Тип задачи не найден.")
                type.transitions.applyOrder(itemIds) { "${it.fromStatusId}:${it.toStatusId}" }
            }
            UiProjectOrder.BOARDS -> {
                val projBoards = boards.filter { it.projectId == projectId }
                val byId = projBoards.associateBy(UiBoard::id)
                if (itemIds.size != projBoards.size || itemIds.toSet() != byId.keys) {
                    false
                } else {
                    val ordered = itemIds.mapIndexed { idx, id ->
                        byId.getValue(id).also { it.sortOrder = idx }
                    }
                    val others = boards.filter { it.projectId != projectId }
                    boards.clear()
                    boards += others
                    boards += ordered
                    true
                }
            }
            UiProjectOrder.CANVASES -> {
                val projCanvases = canvases.filter { it.projectId == projectId }
                val byId = projCanvases.associateBy(UiCanvas::id)
                if (itemIds.size != projCanvases.size || itemIds.toSet() != byId.keys) {
                    false
                } else {
                    val ordered = itemIds.mapIndexed { idx, id ->
                        byId.getValue(id).also { it.sortOrder = idx }
                    }
                    val others = canvases.filter { it.projectId != projectId }
                    canvases.clear()
                    canvases += others
                    canvases += ordered
                    true
                }
            }
            UiProjectOrder.LINK_TYPES -> project.linkTypes.applyOrder(itemIds, UiLinkType::id)
        }
        if (!updated) return UiActionResult(false, error = "Список изменился. Обновите страницу и повторите действие.")
        if (kind == UiProjectOrder.STATUSES) project.statuses.forEachIndexed { index, status -> status.order = index }
        if (kind == UiProjectOrder.PRIORITIES) project.priorities.forEachIndexed { index, priority -> priority.order = index }
        persist()
        return UiActionResult(true, data = project)
    }

    private fun <T> MutableList<T>.applyOrder(ids: List<String>, idOf: (T) -> String): Boolean {
        val byId = associateBy(idOf)
        if (ids.size != size || byId.size != size || ids.toSet() != byId.keys) return false
        val sorted = ids.map(byId::getValue)
        clear()
        addAll(sorted)
        return true
    }

    @Synchronized
    fun createCanvas(actorId: String, projectId: String, name: String?): UiActionResult<UiCanvas> {
        if (!canEditProject(actorId, projectId)) return UiActionResult(false, error = "Нет прав на создание холста.")
        val nextSortOrder = (canvases.filter { it.projectId == projectId }.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val canvas = UiCanvas(
            uid("cv"),
            projectId,
            name?.trim()?.ifBlank { "Новый холст" } ?: "Новый холст",
            mutableListOf(),
            mutableListOf(),
            sortOrder = nextSortOrder
        )
        canvases += canvas
        persist()
        return UiActionResult(true, data = canvas)
    }

    @Synchronized
    fun renameCanvas(actorId: String, canvasId: String, name: String): UiActionResult<UiCanvas> {
        val cv = canvases.find { it.id == canvasId } ?: return UiActionResult(false, error = "Холст не найден.")
        if (!canEditProject(actorId, cv.projectId)) {
            return UiActionResult(false, error = "Недостаточно прав для переименования холста.")
        }
        val clean = name.trim()
        if (clean.isBlank()) return UiActionResult(false, error = "Укажите название холста.")
        cv.name = clean
        persist()
        return UiActionResult(true, data = cv)
    }

    private fun baseStatuses() = listOf(
        UiStatus("st-todo", "К выполнению", "#64748b", "todo", 0),
        UiStatus("st-in-progress", "В работе", "#3b82f6", "in_progress", 1),
        UiStatus("st-review", "На ревью", "#8b5cf6", "in_progress", 2),
        UiStatus("st-done", "Готово", "#22c55e", "done", 3)
    )

    private fun basePriorities() = listOf(
        UiPriority("pr-low", "Низкий", 0),
        UiPriority("pr-normal", "Обычный", 1),
        UiPriority("pr-high", "Высокий", 2),
        UiPriority("pr-critical", "Критический", 3)
    )

    private fun baseLinkTypes() = listOf(
        UiLinkType("lt-blocks", "Блокировка", "блокирует", "заблокирована", false),
        UiLinkType("lt-duplicates", "Дубликат", "дублирует", "дублируется", false),
        UiLinkType("lt-relates", "Связь", "связана с", "связана с", true)
    )

    private fun baseIssueTypes() = listOf(
        UiIssueType(
            "type-epic", "Эпик", "#8b5cf6", "st-todo", listOf("type-story", "type-task", "type-bug"),
            mutableListOf(
                UiTransition("st-todo", "st-in-progress"),
                UiTransition("st-in-progress", "st-done"),
                UiTransition("st-in-progress", "st-todo"),
                UiTransition("st-done", "st-in-progress")
            )
        ),
        UiIssueType(
            "type-story", "Стори", "#10b981", "st-todo", listOf("type-subtask"),
            mutableListOf(
                UiTransition("st-todo", "st-in-progress", listOf("assigneeId")),
                UiTransition("st-in-progress", "st-review"),
                UiTransition("st-in-progress", "st-todo"),
                UiTransition("st-review", "st-done"),
                UiTransition("st-review", "st-in-progress"),
                UiTransition("st-done", "st-in-progress")
            )
        ),
        UiIssueType(
            "type-task", "Задача", "#3b82f6", "st-todo", listOf("type-subtask"),
            mutableListOf(
                UiTransition("st-todo", "st-in-progress"),
                UiTransition("st-in-progress", "st-review"),
                UiTransition("st-in-progress", "st-done"),
                UiTransition("st-in-progress", "st-todo"),
                UiTransition("st-review", "st-done"),
                UiTransition("st-review", "st-in-progress"),
                UiTransition("st-done", "st-in-progress"),
                UiTransition("st-done", "st-todo")
            )
        ),
        UiIssueType(
            "type-bug", "Баг", "#ef4444", "st-todo", listOf("type-subtask"),
            mutableListOf(
                UiTransition("st-todo", "st-in-progress", listOf("assigneeId")),
                UiTransition("st-in-progress", "st-review", listOf("cf-component")),
                UiTransition("st-in-progress", "st-done", listOf("cf-component")),
                UiTransition("st-in-progress", "st-todo"),
                UiTransition("st-review", "st-done"),
                UiTransition("st-review", "st-in-progress"),
                UiTransition("st-done", "st-in-progress")
            )
        ),
        UiIssueType(
            "type-subtask", "Подзадача", "#06b6d4", "st-todo", emptyList(),
            mutableListOf(
                UiTransition("st-todo", "st-in-progress"),
                UiTransition("st-todo", "st-done"),
                UiTransition("st-in-progress", "st-done"),
                UiTransition("st-in-progress", "st-todo"),
                UiTransition("st-done", "st-in-progress")
            )
        )
    )

    private fun baseCustomFields() = listOf(
        UiCustomField(
            "cf-component", "Компонент", "Подсистема", "single_select", false, emptyList(), null,
            mutableListOf(
                UiFieldOption("opt-backend", "Backend"),
                UiFieldOption("opt-frontend", "Frontend"),
                UiFieldOption("opt-canvas", "Холст"),
                UiFieldOption("opt-mcp", "MCP / API"),
                UiFieldOption("opt-infra", "Инфраструктура")
            )
        ),
        UiCustomField("cf-points", "Оценка (SP)", "Story points", "number", false, listOf("type-story", "type-task", "type-bug")),
        UiCustomField(
            "cf-envs", "Среды", "Окружения", "multi_select", false, listOf("type-bug", "type-task"), null,
            mutableListOf(
                UiFieldOption("env-local", "Compose Local"),
                UiFieldOption("env-staging", "Staging"),
                UiFieldOption("env-prod", "Production")
            )
        ),
        UiCustomField("cf-needs-docs", "Требует документации", "Отразить в docs", "boolean", false, emptyList(), false),
        UiCustomField("cf-spec-url", "Ссылка на RFC / PR", "Внешняя ссылка", "url", false),
        UiCustomField("cf-reviewer", "Ревьюер", "Проверяющий", "user", false, listOf("type-story", "type-task", "type-bug"))
    )

    // --- Lookups & RBAC ---
    fun getUser(id: String?) = users.find { it.id == id }
    fun findUserByLogin(login: String): UiUser? {
        val clean = login.trim().lowercase()
        return users.find { it.handle.equals(clean, true) || it.email.equals(clean, true) }
    }

    private fun computeInitials(name: String): String {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        return when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.size == 1 -> parts[0].take(2).uppercase()
            else -> "УЗ"
        }
    }

    @Synchronized
    fun createUserAccount(
        actorId: String,
        workspaceId: String,
        name: String,
        handle: String,
        email: String,
        title: String,
        rawPassword: String,
        workspaceRole: String
    ): UiActionResult<UiUser> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Только владелец или администратор пространства может создавать УЗ.")
        }
        val cleanName = name.trim()
        val cleanHandle = handle.trim().lowercase().replace(Regex("[^a-z0-9_.-]"), "")
        val cleanEmail = email.trim().lowercase()

        if (cleanName.isBlank()) return UiActionResult(false, error = "Укажите имя пользователя.")
        if (cleanHandle.length < 2) return UiActionResult(false, error = "Логин должен содержать минимум 2 латинских символа.")
        if (!cleanEmail.contains("@")) return UiActionResult(false, error = "Укажите корректный email.")
        if (rawPassword.length < 4) return UiActionResult(false, error = "Пароль должен быть не короче 4 символов.")
        if (users.any { it.handle.equals(cleanHandle, true) }) {
            return UiActionResult(false, error = "Логин @$cleanHandle уже занят.")
        }
        if (users.any { it.email.equals(cleanEmail, true) }) {
            return UiActionResult(false, error = "Email $cleanEmail уже используется.")
        }

        val allowedRole = if (workspaceRole in setOf("workspace_admin", "member", "viewer")) workspaceRole else "member"
        if (allowedRole == "workspace_admin" && getWorkspaceRole(actorId, workspaceId) != "workspace_owner") {
            return UiActionResult(false, error = "Назначать администратора пространства может только владелец.")
        }

        val created = UiUser(
            id = uuidStr(),
            name = cleanName,
            handle = cleanHandle,
            email = cleanEmail,
            initials = computeInitials(cleanName),
            title = title.trim(),
            passwordHash = passwordEncoder.encode(rawPassword)!!,
            enabled = true
        )
        users += created
        getWorkspace(workspaceId)?.members?.add(UiWorkspaceMember(created.id, allowedRole))
        persist()
        return UiActionResult(true, data = created)
    }

    @Synchronized
    fun updateUserAccount(
        actorId: String,
        workspaceId: String,
        targetUserId: String,
        name: String,
        email: String,
        title: String,
        newPassword: String?,
        enabled: Boolean?
    ): UiActionResult<UiUser> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Недостаточно прав для редактирования УЗ.")
        }
        val user = getUser(targetUserId) ?: return UiActionResult(false, error = "Учётная запись не найдена.")
        val cleanName = name.trim()
        val cleanEmail = email.trim().lowercase()
        if (cleanName.isBlank()) return UiActionResult(false, error = "Имя не может быть пустым.")
        if (!cleanEmail.contains("@")) return UiActionResult(false, error = "Укажите корректный email.")
        if (users.any { it.id != user.id && it.email.equals(cleanEmail, true) }) {
            return UiActionResult(false, error = "Email $cleanEmail уже занят другой УЗ.")
        }
        if (!newPassword.isNullOrBlank()) {
            if (newPassword.length < 4) return UiActionResult(false, error = "Новый пароль должен быть не короче 4 символов.")
            user.passwordHash = passwordEncoder.encode(newPassword)!!
        }
        if (enabled != null) {
            val isOwnerAnywhere = workspaces.any { it.ownerId == user.id }
            if (!enabled && isOwnerAnywhere) {
                return UiActionResult(false, error = "Нельзя отключить учётную запись владельца пространства.")
            }
            user.enabled = enabled
        }
        user.name = cleanName
        user.initials = computeInitials(cleanName)
        user.email = cleanEmail
        user.title = title.trim()
        persist()
        return UiActionResult(true, data = user)
    }

    @Synchronized
    fun setUserWorkspaceAccess(
        actorId: String,
        workspaceId: String,
        targetUserId: String,
        role: String
    ): UiActionResult<Unit> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Недостаточно прав администратора пространства.")
        }
        val ws = getWorkspace(workspaceId) ?: return UiActionResult(false, error = "Пространство не найдено.")
        if (ws.ownerId == targetUserId) {
            return UiActionResult(false, error = "Роль владельца пространства нельзя изменить здесь.")
        }
        if (role == "workspace_admin" && getWorkspaceRole(actorId, workspaceId) != "workspace_owner") {
            return UiActionResult(false, error = "Назначать администратора пространства может только владелец.")
        }
        if (role.isBlank()) {
            ws.members.removeIf { it.userId == targetUserId }
            projects.filter { it.workspaceId == workspaceId }.forEach { p ->
                p.members.removeIf { it.userId == targetUserId }
            }
        } else {
            val existing = ws.members.find { it.userId == targetUserId }
            if (existing != null) existing.role = role else ws.members += UiWorkspaceMember(targetUserId, role)
        }
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun setUserProjectAccess(
        actorId: String,
        projectId: String,
        targetUserId: String,
        role: String
    ): UiActionResult<Unit> {
        val proj = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) {
            return UiActionResult(false, error = "Недостаточно прав для настройки доступа к проекту ${proj.key}.")
        }
        if (role.isBlank()) {
            proj.members.removeIf { it.userId == targetUserId }
        } else {
            if (getWorkspaceRole(targetUserId, proj.workspaceId) == null) {
                return UiActionResult(false, error = "Сначала добавьте пользователя в пространство проекта.")
            }
            val existing = proj.members.find { it.userId == targetUserId }
            if (existing != null) existing.role = role else proj.members += UiProjectMember(targetUserId, role)
        }
        persist()
        return UiActionResult(true)
    }
    fun getWorkspace(id: String) = workspaces.find { it.id == id }
    fun getProject(id: String) = projects.find { it.id == id }
    fun getIssueById(id: String) = issues.find { it.id == id }
    fun getIssueByKey(key: String) = issues.find { it.key.equals(key, ignoreCase = true) }

    fun getWorkspaceRole(userId: String, workspaceId: String): String? =
        getWorkspace(workspaceId)?.members?.find { it.userId == userId }?.role

    fun getExplicitProjectRole(userId: String, projectId: String): String =
        getProject(projectId)?.members?.find { it.userId == userId }?.role ?: ""

    fun getProjectRole(userId: String, projectId: String): String? {
        val proj = getProject(projectId) ?: return null
        val wsRole = getWorkspaceRole(userId, proj.workspaceId) ?: return null
        val explicit = proj.members.find { it.userId == userId }?.role
        if (proj.isPrivate) {
            return if (wsRole == "workspace_owner") "project_admin" else explicit
        }
        if (explicit != null) return explicit
        return when (wsRole) {
            "workspace_owner", "workspace_admin" -> "project_admin"
            "member" -> "member"
            else -> "viewer"
        }
    }

    fun canAccessProject(userId: String, projectId: String) = getProjectRole(userId, projectId) != null
    fun canEditProject(userId: String, projectId: String) = getProjectRole(userId, projectId) in setOf("project_admin", "member")
    fun canAdminProject(userId: String, projectId: String): Boolean {
        val proj = getProject(projectId) ?: return false
        val wsRole = getWorkspaceRole(userId, proj.workspaceId) ?: return false
        if (wsRole == "workspace_owner") return true
        val pRole = getProjectRole(userId, projectId) ?: return false
        return pRole == "project_admin" || wsRole == "workspace_admin"
    }

    fun canAdminWorkspace(userId: String, workspaceId: String) =
        getWorkspaceRole(userId, workspaceId) in setOf("workspace_owner", "workspace_admin")

    fun accessibleWorkspaces(userId: String) =
        workspaces.filter { ws -> ws.members.any { it.userId == userId } }

    fun accessibleProjects(userId: String, workspaceId: String) =
        projects.filter { it.workspaceId == workspaceId && canAccessProject(userId, it.id) }

    fun assignableUsers(projectId: String) =
        users.filter { canAccessProject(it.id, projectId) }

    fun projectBoards(projectId: String) = boards.filter { it.projectId == projectId }.sortedBy { it.sortOrder }
    fun projectCanvases(projectId: String) = canvases.filter { it.projectId == projectId }.sortedBy { it.sortOrder }

    fun visibleTokens(userId: String, workspaceId: String) =
        tokens.filter { workspaceId in it.workspaceIds }
            .map { if (it.subjectUserId == userId) it else it.copy(tokenValue = "") }

    fun roleLabel(role: String?): String = when (role) {
        "workspace_owner" -> "Владелец"
        "workspace_admin" -> "Администратор"
        "project_admin" -> "Админ проекта"
        "member" -> "Участник"
        "viewer" -> "Наблюдатель"
        else -> "Нет доступа"
    }

    fun fieldLabel(project: UiProject, fieldId: String): String =
        systemLabels[fieldId] ?: project.customFields.find { it.id == fieldId }?.name ?: fieldId

    fun formatValue(project: UiProject, fieldId: String, value: Any?): String {
        if (value == null || value.toString().isBlank()) return "Не задано"
        return when (fieldId) {
            "statusId" -> project.statuses.find { it.id == value }?.name ?: value.toString()
            "priorityId" -> project.priorities.find { it.id == value }?.name ?: value.toString()
            "typeId" -> project.issueTypes.find { it.id == value }?.name ?: value.toString()
            "assigneeId", "requesterId" -> getUser(value.toString())?.name ?: "Не назначен"
            "parentId" -> getIssueById(value.toString())?.key ?: value.toString()
            "archived" -> if (value == true) "В архиве" else "Активна"
            "tags" -> (value as? List<*>)?.joinToString(", ") { "#$it" } ?: value.toString()
            else -> {
                val cf = project.customFields.find { it.id == fieldId }
                when (cf?.type) {
                    "boolean" -> if (value == true) "Да" else "Нет"
                    "user" -> getUser(value.toString())?.name ?: value.toString()
                    "single_select" -> cf.options.find { it.id == value }?.label ?: value.toString()
                    "multi_select" -> (value as? List<*>)?.mapNotNull { v -> cf.options.find { it.id == v }?.label }?.joinToString(", ") ?: ""
                    else -> value.toString()
                }
            }
        }
    }

    // --- Dynamic / Computed Custom Fields & Board Matching ---
    fun extractRegexValue(
        issue: UiIssue,
        sourceField: String?,
        pattern: String?,
        groupIndex: Int = 1,
        fallbackValue: String? = null
    ): String? {
        val fallback = fallbackValue?.trim()?.takeIf { it.isNotBlank() }
        val pat = pattern?.trim()?.takeIf { it.isNotBlank() } ?: return fallback
        val text = when (sourceField) {
            "description" -> issue.description
            "key" -> issue.key
            "tags" -> issue.tags.joinToString(" ")
            else -> issue.title
        }
        return try {
            val match = Regex(pat).find(text)
            val extracted = if (match != null) {
                val idx = groupIndex.coerceAtLeast(0)
                if (idx < match.groupValues.size && match.groupValues[idx].isNotBlank()) match.groupValues[idx]
                else match.value
            } else null
            extracted?.trim()?.takeIf { it.isNotBlank() } ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    fun computeFieldValue(issue: UiIssue, cf: UiCustomField): String? {
        if (cf.type != "computed") return null
        return extractRegexValue(issue, cf.sourceField, cf.pattern, cf.groupIndex, cf.fallbackValue)
    }

    fun effectiveCustomFieldValue(project: UiProject, issue: UiIssue, fieldId: String): Any? {
        val cf = project.customFields.find { it.id == fieldId }
        if (cf?.type == "computed") return computeFieldValue(issue, cf)
        return issue.customFields[fieldId]
    }

    private fun conditionValuesList(raw: Any?): List<String> = when (raw) {
        null -> emptyList()
        is List<*> -> raw.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotBlank) }
        else -> raw.toString().split(",").map { it.trim() }.filter { it.isNotBlank() }
    }

    private fun boardRangeComparison(project: UiProject, field: String, actual: Any?, expected: Any?): Int? {
        if (actual == null || expected == null) return null
        val fieldType = if (field == "dueDate") "date" else project.customFields.find { it.id == field }?.type
        return when (fieldType) {
            "date" -> runCatching { LocalDate.parse(actual.toString()).compareTo(LocalDate.parse(expected.toString())) }.getOrNull()
            "number" -> actual.toString().toBigDecimalOrNull()?.let { left ->
                expected.toString().toBigDecimalOrNull()?.let(left::compareTo)
            }
            else -> null
        }
    }

    private fun boardListMove(current: List<String>, source: List<String>, destination: List<String>): List<String> =
        (current.filterNot { it in source } + destination).distinct()

    private fun matchesCondition(project: UiProject, issue: UiIssue, c: UiBoardCondition): Boolean {
        val actual: Any? = when (c.field) {
            "title" -> issue.title
            "key" -> issue.key
            "description" -> issue.description
            "tags" -> issue.tags
            "typeId" -> issue.typeId
            "statusId" -> issue.statusId
            "statusCategory" -> project.statuses.find { it.id == issue.statusId }?.category
            "priorityId" -> issue.priorityId
            "assigneeId" -> issue.assigneeId
            "dueDate" -> issue.dueDate
            else -> effectiveCustomFieldValue(project, issue, c.field)
        }
        val actualList: List<String> = when (actual) {
            null -> emptyList()
            is List<*> -> actual.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotBlank) }
            else -> listOf(actual.toString().trim()).filter { it.isNotBlank() }
        }
        return when (c.operator) {
            "eq" -> actual?.toString().orEmpty() == c.value?.toString().orEmpty() && (actual != null || c.value == null)
            "neq" -> actual?.toString().orEmpty() != c.value?.toString().orEmpty()
            "in" -> {
                val allowed = conditionValuesList(c.value)
                allowed.isNotEmpty() && actualList.any { a -> allowed.any { it.equals(a, ignoreCase = true) } }
            }
            "not_in" -> {
                val forbidden = conditionValuesList(c.value)
                forbidden.isEmpty() || actualList.none { a -> forbidden.any { it.equals(a, ignoreCase = true) } }
            }
            "gt", "gte", "lt", "lte" -> boardRangeComparison(project, c.field, actual, c.value)?.let {
                when (c.operator) {
                    "gt" -> it > 0
                    "gte" -> it >= 0
                    "lt" -> it < 0
                    else -> it <= 0
                }
            } == true
            "is_empty" -> actualList.isEmpty()
            "is_not_empty" -> actualList.isNotEmpty()
            "contains" -> {
                val needle = c.value?.toString()?.trim().orEmpty()
                if (needle.isEmpty()) true
                else if (actual is List<*>) actual.any { it?.toString()?.contains(needle, ignoreCase = true) == true }
                else actual?.toString()?.contains(needle, ignoreCase = true) == true
            }
            "regex" -> {
                val pat = c.value?.toString()?.trim().orEmpty()
                if (pat.isEmpty()) false
                else try {
                    val text = if (actual is List<*>) actual.joinToString(" ") else actual?.toString().orEmpty()
                    Regex(pat).containsMatchIn(text)
                } catch (_: Exception) {
                    false
                }
            }
            else -> false
        }
    }

    private fun matchesConditionSet(
        project: UiProject,
        issue: UiIssue,
        conditions: List<UiBoardCondition>,
        matchMode: String
    ): Boolean {
        if (conditions.isEmpty()) return true
        return if (matchMode == "any") {
            conditions.any { matchesCondition(project, issue, it) }
        } else {
            conditions.all { matchesCondition(project, issue, it) }
        }
    }

    private fun matchesBoardFilter(project: UiProject, issue: UiIssue, board: UiBoard): Boolean =
        matchesConditionSet(project, issue, board.filterConditions, board.filterMatchMode)

    private fun belongsToColumn(project: UiProject, issue: UiIssue, board: UiBoard, column: UiBoardColumn, respectFilter: Boolean = true): Boolean {
        if (respectFilter && !matchesBoardFilter(project, issue, board)) return false
        return when (board.groupBy) {
            "status" -> issue.statusId == column.value
            "assignee" -> if (column.isEmptyColumn) issue.assigneeId == null else issue.assigneeId == column.value
            "priority" -> issue.priorityId == column.value
            "type" -> issue.typeId == column.value
            "tags" -> if (column.isEmptyColumn) issue.tags.isEmpty() else column.value?.toString() in issue.tags
            "custom_field" -> {
                val value = board.groupFieldId?.let { effectiveCustomFieldValue(project, issue, it) }
                when {
                    value is List<*> -> if (column.isEmptyColumn) value.isEmpty() else column.value in value
                    column.isEmptyColumn -> value == null || value.toString().isBlank()
                    else -> value == column.value
                }
            }
            "regex" -> {
                val value = extractRegexValue(issue, board.groupRegexSource, board.groupRegexPattern, board.groupRegexIndex)
                if (column.isEmptyColumn) value.isNullOrBlank() else value == column.value?.toString()
            }
            "custom_rules" -> board.columns.firstOrNull { col ->
                matchesConditionSet(project, issue, col.conditions, col.matchMode)
            }?.id == column.id
            else -> false
        }
    }

    fun buildColumnsForGrouping(
        proj: UiProject,
        groupBy: String,
        groupFieldId: String?,
        existingColumns: List<UiBoardColumn> = emptyList(),
        filterConditions: List<UiBoardCondition> = emptyList(),
        filterMatchMode: String = "all",
        groupRegexSource: String? = null,
        groupRegexPattern: String? = null,
        groupRegexIndex: Int = 1
    ): MutableList<UiBoardColumn> {
        val eligibleIssues = issues.filter {
            it.projectId == proj.id && !it.archived && matchesConditionSet(proj, it, filterConditions, filterMatchMode)
        }
        return when (groupBy) {
            "status" -> proj.statuses.filter { !it.archived }.map { UiBoardColumn(uid("col"), it.name, it.id) }.toMutableList()
            "priority" -> proj.priorities.filter { !it.archived }.map { UiBoardColumn(uid("col"), it.name, it.id) }.toMutableList()
            "type" -> proj.issueTypes.filter { !it.archived }.map { UiBoardColumn(uid("col"), it.name, it.id) }.toMutableList()
            "assignee" -> (listOf(UiBoardColumn(uid("col"), "Без исполнителя", null, true)) +
                assignableUsers(proj.id).map { UiBoardColumn(uid("col"), it.name, it.id) }).toMutableList()
            "tags" -> {
                val distinctTags = eligibleIssues
                    .flatMap { it.tags }
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .sorted()
                mergeDynamicValueColumns(distinctTags, existingColumns, emptyTitle = "Без тега", includeEmpty = true)
            }
            "regex" -> {
                val values = eligibleIssues
                    .mapNotNull { extractRegexValue(it, groupRegexSource, groupRegexPattern, groupRegexIndex) }
                    .distinct()
                    .sorted()
                val hasUnmatched = eligibleIssues.any {
                    extractRegexValue(it, groupRegexSource, groupRegexPattern, groupRegexIndex).isNullOrBlank()
                }
                mergeDynamicValueColumns(
                    values,
                    existingColumns,
                    emptyTitle = "Без совпадения",
                    includeEmpty = hasUnmatched || values.isEmpty()
                )
            }
            "custom_field" -> {
                val cf = proj.customFields.find { it.id == groupFieldId }
                when (cf?.type) {
                    "boolean" -> mutableListOf(
                        UiBoardColumn(uid("col"), "Да", true),
                        UiBoardColumn(uid("col"), "Нет", false)
                    )
                    "single_select", "multi_select" -> (listOf(UiBoardColumn(uid("col"), "Не задано", null, true)) +
                        cf.options.filter { !it.archived }.map { UiBoardColumn(uid("col"), it.label, it.id) }).toMutableList()
                    "computed", "string" -> {
                        val values = eligibleIssues
                            .mapNotNull { effectiveCustomFieldValue(proj, it, cf.id)?.toString()?.trim()?.takeIf(String::isNotBlank) }
                            .distinct()
                            .sorted()
                        val hasUnmatched = eligibleIssues.any {
                            effectiveCustomFieldValue(proj, it, cf.id)?.toString().isNullOrBlank()
                        }
                        mergeDynamicValueColumns(
                            values,
                            existingColumns,
                            emptyTitle = "Не задано",
                            includeEmpty = hasUnmatched || values.isEmpty()
                        )
                    }
                    else -> mutableListOf(UiBoardColumn(uid("col"), "Не задано", null, true))
                }
            }
            else -> mutableListOf(
                UiBoardColumn(
                    uid("col"),
                    "Высокий приоритет",
                    conditions = listOf(UiBoardCondition("priorityId", "in", listOf("pr-high", "pr-critical"))),
                    dropActions = listOf(UiBoardDropAction("priorityId", "pr-high"))
                ),
                UiBoardColumn(
                    uid("col"),
                    "Прочие",
                    conditions = listOf(UiBoardCondition("statusId", "neq", "st-done"))
                )
            )
        }
    }

    private fun mergeDynamicValueColumns(
        distinctValues: List<String>,
        existingColumns: List<UiBoardColumn>,
        emptyTitle: String,
        includeEmpty: Boolean
    ): MutableList<UiBoardColumn> {
        val valueSet = distinctValues.toSet()
        val result = mutableListOf<UiBoardColumn>()
        val seenValues = mutableSetOf<String>()
        var hasEmpty = false

        for (col in existingColumns) {
            if (col.isEmptyColumn) {
                if (includeEmpty) {
                    result += col
                    hasEmpty = true
                }
            } else {
                val v = col.value?.toString()
                if (v != null && v in valueSet && seenValues.add(v)) {
                    result += col
                }
            }
        }
        for (v in distinctValues) {
            if (seenValues.add(v)) {
                result += UiBoardColumn(uid("col"), v, v)
            }
        }
        if (includeEmpty && !hasEmpty) {
            result += UiBoardColumn(uid("col"), emptyTitle, null, true)
        }
        return result
    }

    fun syncDynamicBoardsForProject(projectId: String) {
        val proj = getProject(projectId) ?: return
        for (board in boards) {
            if (board.projectId != projectId) continue
            val isDynamicField = board.groupBy == "custom_field" &&
                proj.customFields.find { it.id == board.groupFieldId }?.type in setOf("computed", "string")
            if (board.groupBy == "tags" || board.groupBy == "regex" || isDynamicField) {
                val refreshed = buildColumnsForGrouping(
                    proj,
                    board.groupBy,
                    board.groupFieldId,
                    board.columns,
                    board.filterConditions,
                    board.filterMatchMode,
                    board.groupRegexSource,
                    board.groupRegexPattern,
                    board.groupRegexIndex
                )
                board.columns.clear()
                board.columns.addAll(refreshed)
            }
        }
    }

    private val customFieldTypes = setOf("string", "text", "number", "boolean", "date", "single_select", "multi_select", "user", "url", "computed")

    private fun UiCustomField.appliesTo(typeId: String): Boolean =
        applicableTypeIds.isEmpty() || typeId in applicableTypeIds

    private fun isValidFieldValue(project: UiProject, field: UiCustomField, value: Any?, previous: Any? = null): Boolean {
        if (value == null) return true
        val activeOptions = field.options.filterNot { it.archived }.map { it.id }.toSet()
        return when (field.type) {
            "string", "text" -> value is String
            "number" -> value is Number && value.toString().toBigDecimalOrNull()
                ?.stripTrailingZeros()?.let { it.scale() <= 100 && it.precision() - it.scale().toLong() <= 900 } == true
            "boolean" -> value is Boolean
            "date" -> value is String && runCatching { LocalDate.parse(value).year in 1..9999 }.getOrDefault(false)
            "url" -> value is String && runCatching { URI(value).let { it.scheme?.lowercase() in setOf("http", "https") && it.host != null } }.getOrDefault(false)
            "user" -> value is String && getUser(value)?.enabled == true && canAccessProject(value, project.id)
            "single_select" -> value is String && value in activeOptions
            "multi_select" -> value is List<*> && value.distinct().size == value.size &&
                value.all { it is String && (it in activeOptions || (previous as? List<*>)?.contains(it) == true) }
            else -> false
        }
    }

    private fun normalizeTags(tags: List<String>): MutableList<String> =
        tags.map { it.trim().removePrefix("#").trim().lowercase() }.filter(String::isNotEmpty).distinct().toMutableList()

    private fun fieldOptionLabels(raw: String): List<String> =
        raw.split(",").map(String::trim).filter(String::isNotEmpty).distinctBy(String::lowercase)

    @Synchronized
    fun addCustomField(
        actorId: String,
        projectId: String,
        name: String,
        type: String,
        description: String,
        required: Boolean,
        optionsRaw: String,
        sourceField: String?,
        pattern: String?,
        groupIndex: Int,
        fallbackValue: String?,
        applicableTypeIds: List<String> = emptyList(),
        defaultValue: Any? = null
    ): UiActionResult<UiCustomField> {
        val proj = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) {
            return UiActionResult(false, error = "Требуются права администратора проекта.")
        }
        val cleanName = name.trim()
        if (cleanName.isBlank()) return UiActionResult(false, error = "Укажите название поля.")
        val cleanType = type.trim().ifBlank { "string" }
        if (cleanType !in customFieldTypes) return UiActionResult(false, error = "Неизвестный тип поля.")
        if (applicableTypeIds.any { id -> proj.issueTypes.none { it.id == id } }) {
            return UiActionResult(false, error = "Неизвестный тип задачи для поля.")
        }
        val cleanPattern = pattern?.trim()?.takeIf { it.isNotBlank() }
        if (cleanType == "computed") {
            if (cleanPattern == null) {
                return UiActionResult(false, error = "Для автовычисляемого поля укажите регулярное выражение.")
            }
            try {
                Regex(cleanPattern)
            } catch (ex: Exception) {
                return UiActionResult(false, error = "Некорректное регулярное выражение: ${ex.message}")
            }
        }
        val opts = fieldOptionLabels(optionsRaw)
            .mapIndexed { idx, lbl -> UiFieldOption("opt-${UUID.randomUUID().toString().take(5)}-$idx", lbl) }
            .toMutableList()
        val optionsByLabel = opts.associate { it.label.lowercase() to it.id }
        val default = when (cleanType) {
            "single_select" -> (defaultValue as? String)?.let { optionsByLabel[it.lowercase()] ?: it } ?: defaultValue
            "multi_select" -> (defaultValue as? List<*>)?.map { if (it is String) optionsByLabel[it.lowercase()] ?: it else it } ?: defaultValue
            else -> defaultValue
        }
        val cf = UiCustomField(
            id = "cf-${UUID.randomUUID().toString().take(6)}",
            name = cleanName,
            description = description.trim(),
            type = cleanType,
            required = if (cleanType == "computed") false else required,
            applicableTypeIds = applicableTypeIds.distinct(),
            defaultValue = default,
            options = opts,
            archived = false,
            sourceField = if (cleanType == "computed") (sourceField?.trim()?.ifBlank { "title" } ?: "title") else null,
            pattern = if (cleanType == "computed") cleanPattern else null,
            groupIndex = if (cleanType == "computed") groupIndex.coerceAtLeast(0) else 1,
            fallbackValue = if (cleanType == "computed") fallbackValue?.trim()?.takeIf { it.isNotBlank() } else null
        )
        if (!isValidFieldValue(proj, cf, default)) {
            return UiActionResult(false, error = "Некорректное значение поля по умолчанию.")
        }
        proj.customFields += cf
        syncDynamicBoardsForProject(projectId)
        persist()
        return UiActionResult(true, data = cf)
    }

    @Synchronized
    fun updateCustomField(
        actorId: String,
        projectId: String,
        fieldId: String,
        name: String?,
        description: String?,
        required: Boolean?,
        optionsRaw: String?,
        sourceField: String?,
        pattern: String?,
        groupIndex: Int?,
        fallbackValue: String?,
        applicableTypeIds: List<String>? = null,
        defaultValue: Any? = null,
        updateDefault: Boolean = false
    ): UiActionResult<UiCustomField> {
        val proj = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) {
            return UiActionResult(false, error = "Требуются права администратора проекта.")
        }
        val index = proj.customFields.indexOfFirst { it.id == fieldId }
        if (index < 0) return UiActionResult(false, error = "Поле не найдено.")
        val current = proj.customFields[index]
        val appliesTo = applicableTypeIds?.distinct() ?: current.applicableTypeIds
        if (appliesTo.any { id -> proj.issueTypes.none { it.id == id } }) {
            return UiActionResult(false, error = "Неизвестный тип задачи для поля.")
        }
        val cf = current.copy(
            options = current.options.toMutableList(), applicableTypeIds = appliesTo,
            defaultValue = if (updateDefault) defaultValue else current.defaultValue
        )
        if (name != null) {
            val clean = name.trim()
            if (clean.isBlank()) return UiActionResult(false, error = "Название поля не может быть пустым.")
            cf.name = clean
        }
        if (description != null) cf.description = description.trim()
        if (required != null && cf.type != "computed") cf.required = required
        if (optionsRaw != null && cf.type in setOf("single_select", "multi_select")) {
            val existingByLabel = cf.options.associateBy { it.label.lowercase() }
            val next = fieldOptionLabels(optionsRaw).mapIndexed { idx, lbl ->
                existingByLabel[lbl.lowercase()]?.copy(label = lbl, archived = false)
                    ?: UiFieldOption("opt-${UUID.randomUUID().toString().take(5)}-$idx", lbl)
            }
            val removed = cf.options.filter { old -> next.none { it.id == old.id } }.map { it.copy(archived = true) }
            cf.options.clear()
            cf.options.addAll(next + removed)
        }
        if (cf.type == "computed") {
            if (pattern != null) {
                val cleanPattern = pattern.trim()
                if (cleanPattern.isBlank()) {
                    return UiActionResult(false, error = "Регулярное выражение не может быть пустым.")
                }
                try {
                    Regex(cleanPattern)
                } catch (ex: Exception) {
                    return UiActionResult(false, error = "Некорректное регулярное выражение: ${ex.message}")
                }
                cf.pattern = cleanPattern
            }
            if (sourceField != null) cf.sourceField = sourceField.trim().ifBlank { "title" }
            if (groupIndex != null) cf.groupIndex = groupIndex.coerceAtLeast(0)
            if (fallbackValue != null) cf.fallbackValue = fallbackValue.trim().takeIf { it.isNotBlank() }
        }
        if (!isValidFieldValue(proj, cf, cf.defaultValue)) {
            return UiActionResult(false, error = "Укажите допустимое значение по умолчанию или очистите его.")
        }
        if (proj.issueTypes.any { type -> type.requiresField(fieldId) && !cf.appliesTo(type.id) }) {
            return UiActionResult(false, error = "Сначала уберите это поле из обязательных полей рабочего процесса.")
        }
        proj.customFields[index] = cf
        syncDynamicBoardsForProject(projectId)
        persist()
        return UiActionResult(true, data = cf)
    }

    fun getColumnIssues(
        userId: String,
        board: UiBoard,
        column: UiBoardColumn,
        q: String? = null,
        priorityFilter: String? = null,
        typeFilter: String? = null
    ): List<UiIssue> {
        val project = getProject(board.projectId) ?: return emptyList()
        if (!canAccessProject(userId, project.id)) return emptyList()

        val query = q?.trim()?.lowercase().orEmpty()
        val base = issues.filter { iss ->
            iss.projectId == board.projectId &&
                !iss.archived &&
                (query.isEmpty() || "${iss.key} ${iss.title} ${iss.description}".lowercase().contains(query)) &&
                (priorityFilter.isNullOrBlank() || iss.priorityId == priorityFilter) &&
                (typeFilter.isNullOrBlank() || iss.typeId == typeFilter)
        }

        val matched = base.filterTo(mutableListOf()) { belongsToColumn(project, it, board, column) }

        when (board.sortBy) {
            "priority" -> {
                val map = project.priorities.associate { it.id to it.order }
                matched.sortByDescending { map[it.priorityId] ?: 0 }
            }
            "dueDate" -> matched.sortBy { it.dueDate ?: "9999-12-31" }
            "updatedAt" -> matched.sortByDescending { it.updatedAt }
            "key" -> matched.sortBy { it.key }
            else -> {
                val order = board.manualOrder[column.id].orEmpty()
                matched.sortBy { iss ->
                    val idx = order.indexOf(iss.id)
                    if (idx == -1) Int.MAX_VALUE else idx
                }
            }
        }
        return matched
    }

    fun dropPreviewText(userId: String, board: UiBoard, toCol: UiBoardColumn): Pair<Boolean, String> {
        val project = getProject(board.projectId) ?: return false to "Проект не найден"
        if (!canEditProject(userId, project.id)) return false to "Только чтение"
        return when (board.groupBy) {
            "status" -> true to "Статус → «${toCol.title}»"
            "assignee" -> true to if (toCol.isEmptyColumn) "Снять исполнителя" else "Исполнитель → ${toCol.title}"
            "priority" -> true to "Приоритет → «${toCol.title}»"
            "type" -> true to "Тип → «${toCol.title}»"
            "tags" -> true to "Тег → ${toCol.title}"
            "custom_field" -> if (project.customFields.find { it.id == board.groupFieldId }?.type == "computed") {
                false to "Поле вычисляется автоматически"
            } else true to "${fieldLabel(project, board.groupFieldId ?: "")} → «${toCol.title}»"
            "custom_rules" -> {
                if (toCol.dropActions.isEmpty()) false to "Нет однозначного действия при переносе"
                else true to toCol.dropActions.joinToString("; ") {
                    "${fieldLabel(project, it.field)} → ${formatValue(project, it.field, it.value)}"
                }
            }
            else -> false to "Перенос недоступен"
        }
    }

    private fun isFilled(issue: UiIssue, fieldId: String): Boolean {
        val v: Any? = when (fieldId) {
            "title" -> issue.title
            "description" -> issue.description
            "assigneeId" -> issue.assigneeId
            "dueDate" -> issue.dueDate
            else -> issue.customFields[fieldId]
        }
        return when (v) {
            null -> false
            is Boolean -> true
            is List<*> -> v.isNotEmpty()
            else -> v.toString().isNotBlank()
        }
    }

    private fun buildMissingFieldMeta(project: UiProject, fieldId: String): UiMissingField {
        if (fieldId == "assigneeId") {
            return UiMissingField(
                id = "assigneeId",
                label = "Исполнитель",
                kind = "system",
                inputType = "select",
                options = assignableUsers(project.id).map { mapOf("value" to it.id, "label" to it.name) }
            )
        }
        val cf = project.customFields.find { it.id == fieldId }
        if (cf?.type == "single_select") {
            return UiMissingField(
                id = cf.id,
                label = cf.name,
                kind = "custom",
                inputType = "select",
                options = cf.options.filter { !it.archived }.map { mapOf("value" to it.id, "label" to it.label) }
            )
        }
        return UiMissingField(
            id = fieldId,
            label = fieldLabel(project, fieldId),
            kind = if (fieldId in systemLabels) "system" else "custom",
            inputType = "text"
        )
    }

    private fun wouldCreateCycle(issueId: String, newParentId: String): Boolean {
        if (issueId == newParentId) return true
        var cur: String? = newParentId
        val seen = mutableSetOf(issueId)
        while (cur != null) {
            if (!seen.add(cur)) return true
            cur = getIssueById(cur)?.parentId
        }
        return false
    }

    private fun validateCandidate(project: UiProject, candidate: UiIssue, previous: UiIssue?): UiActionResult<Unit> {
        val typeDef = project.issueTypes.find { it.id == candidate.typeId }
            ?: return UiActionResult(false, error = "Неизвестный тип задачи.")
        if (typeDef.archived && previous?.typeId != candidate.typeId) {
            return UiActionResult(false, error = "Архивный тип нельзя назначить задаче.")
        }
        if (previous?.statusId != candidate.statusId && project.statuses.none { it.id == candidate.statusId && !it.archived }) {
            return UiActionResult(false, error = "Выберите действующий статус.")
        }
        if (previous?.priorityId != candidate.priorityId && project.priorities.none { it.id == candidate.priorityId && !it.archived }) {
            return UiActionResult(false, error = "Выберите действующий приоритет.")
        }
        if (candidate.title.isBlank()) return UiActionResult(false, error = "Заголовок задачи обязателен.")
        if (candidate.assigneeId != null && !canAccessProject(candidate.assigneeId!!, project.id)) {
            return UiActionResult(false, error = "Нельзя назначить пользователя без доступа к проекту.")
        }
        if (candidate.requesterId != previous?.requesterId &&
            (getUser(candidate.requesterId)?.enabled != true || !canAccessProject(candidate.requesterId, project.id))) {
            return UiActionResult(false, error = "Выберите действующего инициатора с доступом к проекту.")
        }

        for ((fieldId, value) in candidate.customFields) {
            val oldValue = previous?.customFields?.get(fieldId)
            if (value == oldValue) continue
            val field = project.customFields.find { it.id == fieldId }
                ?: return UiActionResult(false, error = "Неизвестное поле: $fieldId.")
            if (value != null && (field.archived || field.type == "computed" || !field.appliesTo(candidate.typeId) ||
                    !isValidFieldValue(project, field, value, oldValue))) {
                return UiActionResult(false, error = "Недопустимое значение поля «${field.name}».")
            }
        }

        val dueDate = candidate.dueDate
        if (dueDate != null && previous?.dueDate != dueDate && !runCatching { LocalDate.parse(dueDate).year in 1..9999 }.getOrDefault(false)) {
            return UiActionResult(false, error = "Укажите действительную дату срока выполнения.")
        }

        val missing = mutableListOf<UiMissingField>()
        for (cf in project.customFields) {
            if (cf.archived || !cf.required || cf.type == "computed") continue
            if (cf.applicableTypeIds.isNotEmpty() && candidate.typeId !in cf.applicableTypeIds) continue
            if (!isFilled(candidate, cf.id)) missing += buildMissingFieldMeta(project, cf.id)
        }

        if (previous?.typeId != candidate.typeId) {
            for (fieldId in typeDef.requiredOnCreate) {
                if (!isFilled(candidate, fieldId) && missing.none { it.id == fieldId }) {
                    missing += buildMissingFieldMeta(project, fieldId)
                }
            }
        }

        if (previous != null && previous.statusId != candidate.statusId) {
            val tr = typeDef.transitions.find { it.fromStatusId == previous.statusId && it.toStatusId == candidate.statusId }
                ?: return UiActionResult(
                    false,
                    error = "Переход «${formatValue(project, "statusId", previous.statusId)}» → «${formatValue(project, "statusId", candidate.statusId)}» запрещён для типа «${typeDef.name}»."
                )
            for (req in tr.requiredFieldIds) {
                if (!isFilled(candidate, req) && missing.none { it.id == req }) {
                    missing += buildMissingFieldMeta(project, req)
                }
            }
        }

        if (missing.isNotEmpty()) {
            return UiActionResult(
                false,
                error = "Заполните обязательные поля: ${missing.joinToString(", ") { it.label }}",
                missingFields = missing
            )
        }

        if (candidate.parentId != null && (previous?.parentId != candidate.parentId || previous?.typeId != candidate.typeId)) {
            val par = getIssueById(candidate.parentId!!)
            if (par == null || par.projectId != project.id) {
                return UiActionResult(false, error = "Родительская задача должна быть в том же проекте.")
            }
            if (par.archived && previous?.parentId != par.id) {
                return UiActionResult(false, error = "Нельзя назначить архивную задачу родителем.")
            }
            if (wouldCreateCycle(candidate.id, par.id)) {
                return UiActionResult(false, error = "Обнаружен цикл в иерархии задач.")
            }
            val parType = project.issueTypes.find { it.id == par.typeId }
            if (parType == null || candidate.typeId !in parType.allowedChildTypeIds) {
                return UiActionResult(false, error = "Тип «${parType?.name ?: "?"}» не может содержать «${typeDef.name}».")
            }
        }

        if (previous != null && previous.typeId != candidate.typeId) {
            val invalidChild = issues.find { it.parentId == candidate.id && it.typeId !in typeDef.allowedChildTypeIds }
            if (invalidChild != null) {
                return UiActionResult(false, error = "Выбранный тип не допускает подзадачу ${invalidChild.key}. Сначала измените её тип или родителя.")
            }
        }

        return UiActionResult(true)
    }

    private fun pushNotification(actorId: String, recipientId: String, type: String, issueId: String, preview: String) {
        if (actorId == recipientId) return
        notifications.add(0, UiNotification(uid("ntf"), recipientId, type, issueId, actorId, preview, false, nowIso()))
    }

    @Synchronized
    fun createIssue(
        actorId: String,
        source: String,
        projectId: String,
        title: String,
        description: String = "",
        typeId: String? = null,
        priorityId: String? = null,
        assigneeId: String? = null,
        requesterId: String? = null,
        dueDate: String? = null,
        tags: List<String> = emptyList(),
        parentId: String? = null,
        customFields: Map<String, Any?> = emptyMap(),
        cardColor: String? = null,
        integrationId: String? = null,
        retry: IssueCreateRetry? = null,
        sticky: UiCanvasNode? = null
    ): UiActionResult<UiIssue> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canEditProject(actorId, project.id)) return UiActionResult(false, error = "Нет прав на создание задач.")

        fun replay(): UiActionResult<UiIssue>? {
            if (retry == null) return null
            val (issueId, fingerprint) = creationRetries.find(actorId, projectId, source, retry.key) ?: return null
            if (fingerprint != retry.fingerprint) throw ConflictException("Ключ идемпотентности уже использован для другого запроса.")
            if (getIssueById(issueId) == null) reloadFromDb()
            if (!canEditProject(actorId, projectId)) throw NotFoundException("Проект недоступен.")
            val current = getIssueById(issueId)?.takeIf { it.projectId == projectId }
                ?: throw ConflictException("Задача, созданная этим запросом, удалена.")
            return UiActionResult(true, data = current, replayed = true)
        }
        replay()?.let { return it }

        val selectedParent = parentId?.takeIf { it.isNotBlank() }?.let {
            getIssueById(it)?.takeIf { parent -> parent.projectId == project.id && !parent.archived }
                ?: return UiActionResult(false, error = "Выберите действующую родительскую задачу в том же проекте.")
        }
        val parentTypeId = selectedParent?.typeId
        val allowedChildTypes = project.issueTypes.find { it.id == parentTypeId }?.allowedChildTypeIds
        val activeTypes = project.issueTypes.filter { !it.archived && (allowedChildTypes == null || it.id in allowedChildTypes) }
        val requestedTypeId = typeId?.takeIf { it.isNotBlank() }
        val typeDef = if (requestedTypeId != null) activeTypes.find { it.id == requestedTypeId }
            else activeTypes.find { it.id == project.defaultTypeId } ?: activeTypes.firstOrNull()
        if (typeDef == null) return UiActionResult(false, error = "Выберите доступный тип задачи.")
        val resolvedStatus = typeDef.initialStatusId
        val activePriorities = project.priorities.filterNot { it.archived }
        val requestedPriorityId = priorityId?.takeIf { it.isNotBlank() }
        val priority = if (requestedPriorityId != null) activePriorities.find { it.id == requestedPriorityId }
            else activePriorities.find { it.id == project.defaultPriorityId }
                ?: activePriorities.find { it.id == "pr-normal" }
                ?: activePriorities.find { it.order == 1 }
                ?: activePriorities.firstOrNull()
        if (priority == null) return UiActionResult(false, error = "Выберите доступный приоритет.")
        val ts = nowIso()
        val key = "${project.key}-${project.nextIssueNumber}"

        val mergedCf = mutableMapOf<String, Any?>()
        for (cf in project.customFields) {
            if (!cf.archived && cf.appliesTo(typeDef.id) && cf.defaultValue != null) mergedCf[cf.id] = cf.defaultValue
        }
        mergedCf.putAll(customFields)

        val candidate = UiIssue(
            id = uid("iss"),
            key = key,
            projectId = project.id,
            workspaceId = project.workspaceId,
            title = title.trim(),
            description = description.trim(),
            typeId = typeDef.id,
            statusId = resolvedStatus,
            priorityId = priority.id,
            requesterId = requesterId?.takeIf { it.isNotBlank() } ?: actorId,
            authorId = actorId,
            assigneeId = assigneeId?.takeIf { it.isNotBlank() },
            dueDate = dueDate?.takeIf { it.isNotBlank() },
            tags = normalizeTags(tags),
            customFields = mergedCf,
            parentId = selectedParent?.id,
            cardColor = normalizeCardColor(cardColor),
            history = mutableListOf(UiHistoryEntry(uid("h"), actorId, ts, source, "created", "Создание задачи", null, key)),
            createdAt = ts,
            updatedAt = ts
        )

        val check = validateCandidate(project, candidate, null)
        if (!check.ok) return UiActionResult(false, error = check.error, missingFields = check.missingFields)

        val previousNotifications = notifications.toList()
        val originalSticky = sticky?.copy()
        project.nextIssueNumber += 1
        issues.add(0, candidate)
        try {
            candidate.assigneeId?.let { assignee ->
                pushNotification(actorId, assignee, "assigned", candidate.id, "Назначена задача ${candidate.key}: ${candidate.title}")
            }
            sticky?.apply {
                linkedIssueId = candidate.id
                issueId = candidate.id
                displayAsCard = true
                version += 1
            }
            syncDynamicBoardsForProject(project.id)
            persist(
                integrationId?.let { IntegrationChange(actorId, source, it, "create_issue", "issue", candidate.id) },
                retry?.let { IssueCreateReceipt(actorId, projectId, source, it, candidate.id) }
            )
        } catch (error: RuntimeException) {
            issues.remove(candidate)
            project.nextIssueNumber -= 1
            if (sticky != null && originalSticky != null) {
                sticky.linkedIssueId = originalSticky.linkedIssueId
                sticky.issueId = originalSticky.issueId
                sticky.displayAsCard = originalSticky.displayAsCard
                sticky.version = originalSticky.version
            }
            notifications.clear()
            notifications.addAll(previousNotifications)
            syncDynamicBoardsForProject(project.id)
            if (error is IssueCreateAlreadyRecorded) replay()?.let { return it }
            throw error
        }
        return UiActionResult(true, data = candidate)
    }

    @Synchronized
    fun updateIssue(
        actorId: String,
        source: String,
        issueId: String,
        patch: Map<String, Any?>,
        customPatch: Map<String, Any?> = emptyMap(),
        integrationId: String? = null,
        auditAction: String = "update_issue"
    ): UiActionResult<UiIssue> {
        val existing = getIssueById(issueId) ?: return UiActionResult(false, error = "Задача не найдена.")
        val project = getProject(existing.projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canEditProject(actorId, project.id)) return UiActionResult(false, error = "Нет прав на редактирование.")
        val result = prepareIssueUpdate(actorId, source, project, existing, patch, customPatch)
        val change = integrationId?.let { IntegrationChange(actorId, source, it, auditAction, "issue", issueId) }
        result.data?.let { saveIssueUpdates(actorId, listOf(existing to it), change) }
        return result
    }

    private fun prepareIssueUpdate(
        actorId: String,
        source: String,
        project: UiProject,
        existing: UiIssue,
        patch: Map<String, Any?>,
        customPatch: Map<String, Any?>
    ): UiActionResult<UiIssue> {
        val candidate = existing.copy(
            title = (patch["title"] as? String)?.trim() ?: existing.title,
            description = (patch["description"] as? String) ?: existing.description,
            typeId = (patch["typeId"] as? String) ?: existing.typeId,
            statusId = (patch["statusId"] as? String) ?: existing.statusId,
            priorityId = (patch["priorityId"] as? String) ?: existing.priorityId,
            requesterId = (patch["requesterId"] as? String) ?: existing.requesterId,
            assigneeId = if (patch.containsKey("assigneeId")) (patch["assigneeId"] as? String)?.takeIf { it.isNotBlank() } else existing.assigneeId,
            dueDate = if (patch.containsKey("dueDate")) (patch["dueDate"] as? String)?.takeIf { it.isNotBlank() } else existing.dueDate,
            parentId = if (patch.containsKey("parentId")) (patch["parentId"] as? String)?.takeIf { it.isNotBlank() } else existing.parentId,
            archived = (patch["archived"] as? Boolean) ?: existing.archived,
            cardColor = if (patch.containsKey("cardColor")) normalizeCardColor(patch["cardColor"] as? String) else existing.cardColor,
            tags = (patch["tags"] as? List<*>)?.let { normalizeTags(it.filterIsInstance<String>()) } ?: existing.tags.toMutableList(),
            customFields = existing.customFields.toMutableMap().apply { putAll(customPatch) },
            checklists = existing.checklists,
            comments = existing.comments,
            history = existing.history.toMutableList(),
            updatedAt = nowIso()
        )

        val check = validateCandidate(project, candidate, existing)
        if (!check.ok) return UiActionResult(false, error = check.error, missingFields = check.missingFields)

        val ts = candidate.updatedAt
        fun track(field: String, oldVal: Any?, newVal: Any?) {
            if (oldVal != newVal) {
                candidate.history += UiHistoryEntry(
                    uid("h"), actorId, ts, source, field, fieldLabel(project, field),
                    formatValue(project, field, oldVal), formatValue(project, field, newVal)
                )
            }
        }
        track("title", existing.title, candidate.title)
        track("description", existing.description, candidate.description)
        track("typeId", existing.typeId, candidate.typeId)
        track("statusId", existing.statusId, candidate.statusId)
        track("priorityId", existing.priorityId, candidate.priorityId)
        track("assigneeId", existing.assigneeId, candidate.assigneeId)
        track("requesterId", existing.requesterId, candidate.requesterId)
        track("dueDate", existing.dueDate, candidate.dueDate)
        track("parentId", existing.parentId, candidate.parentId)
        track("archived", existing.archived, candidate.archived)
        track("cardColor", existing.cardColor, candidate.cardColor)
        if (existing.tags != candidate.tags) track("tags", existing.tags, candidate.tags)
        for ((k, v) in customPatch) {
            if (existing.customFields[k] != v) track(k, existing.customFields[k], v)
        }

        return UiActionResult(true, data = candidate)
    }

    private fun saveIssueUpdates(actorId: String, updates: List<Pair<UiIssue, UiIssue>>, auditChange: IntegrationChange? = null) {
        if (updates.isEmpty()) return
        val indices = issues.withIndex().associate { it.value.id to it.index }
        val previousNotifications = notifications.toList()
        try {
            for ((existing, candidate) in updates) {
                issues[indices.getValue(existing.id)] = candidate
                val assignee = candidate.assigneeId
                if (assignee != null && assignee != existing.assigneeId) {
                    pushNotification(actorId, assignee, "assigned", candidate.id, "Назначена задача ${candidate.key}: ${candidate.title}")
                }
            }
            updates.map { it.second.projectId }.distinct().forEach { syncDynamicBoardsForProject(it) }
            persist(auditChange)
        } catch (error: RuntimeException) {
            updates.forEach { (existing, _) -> issues[indices.getValue(existing.id)] = existing }
            notifications.clear()
            notifications.addAll(previousNotifications)
            throw error
        }
    }

    @Synchronized
    fun moveCard(
        actorId: String,
        source: String,
        boardId: String,
        issueId: String,
        fromColId: String,
        toColId: String,
        extraFields: Map<String, Any?> = emptyMap(),
        targetIssueId: String? = null,
        placement: String? = null
    ): UiActionResult<UiIssue> {
        val board = boards.find { it.id == boardId } ?: return UiActionResult(false, error = "Доска не найдена.")
        val project = getProject(board.projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canEditProject(actorId, project.id)) return UiActionResult(false, error = "Нет прав на перенос задач.")
        val issue = getIssueById(issueId)?.takeIf { it.projectId == board.projectId && !it.archived }
            ?: return UiActionResult(false, error = "Задача не найдена на доске.")
        val toCol = board.columns.find { it.id == toColId } ?: return UiActionResult(false, error = "Колонка не найдена.")
        val result = prepareCardMove(actorId, source, project, board, issue, fromColId, toCol, extraFields)
        val moved = result.data?.takeIf { it !== issue }
        moved?.let { saveIssueUpdates(actorId, listOf(issue to it)) }
        if (result.ok && board.sortBy == "manual" && (moved != null || fromColId != toColId || targetIssueId != null)) {
            if (fromColId != toColId) {
                board.manualOrder[fromColId]?.remove(issueId)
            }
            val list = getColumnIssues(actorId, board, toCol).map { it.id }.toMutableList()
            list.remove(issueId)
            val targetIdx = targetIssueId?.takeIf { it != issueId }?.let { list.indexOf(it) } ?: -1
            if (targetIdx >= 0 && placement in setOf("before", "after")) {
                val insertionIndex = if (placement == "after") targetIdx + 1 else targetIdx
                list.add(insertionIndex, issueId)
            } else {
                list.add(issueId)
            }
            board.manualOrder[toColId] = list
            persist()
        }
        return result
    }

    @Synchronized
    fun moveCards(
        actorId: String,
        source: String,
        boardId: String,
        cards: List<UiCardMove>,
        toColId: String
    ): UiActionResult<UiBulkMoveResult> {
        val board = boards.find { it.id == boardId } ?: return UiActionResult(false, error = "Доска не найдена.")
        val project = getProject(board.projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canEditProject(actorId, project.id)) return UiActionResult(false, error = "Нет прав на перенос задач.")
        val target = board.columns.find { it.id == toColId } ?: return UiActionResult(false, error = "Колонка не найдена.")
        if (cards.isEmpty()) return UiActionResult(false, error = "Выберите задачи для переноса.")
        val projectIssues = issues.filter { it.projectId == board.projectId && !it.archived }.associateBy(UiIssue::id)
        val updates = mutableListOf<Pair<UiIssue, UiIssue>>()
        val outcomes = cards.distinctBy(UiCardMove::issueId).map { card ->
            val issue = projectIssues[card.issueId]
                ?: return@map UiCardMoveOutcome(card.issueId, error = "Задача не найдена на доске.")
            val result = prepareCardMove(actorId, source, project, board, issue, card.fromColId, target, emptyMap())
            val updated = result.data
            val moved = updated != null && updated !== issue
            if (updated != null && moved) updates += issue to updated
            UiCardMoveOutcome(issue.id, moved, result.error, result.missingFields)
        }
        saveIssueUpdates(actorId, updates)
        return UiActionResult(true, data = UiBulkMoveResult(outcomes))
    }

    @Synchronized
    fun bulkUpdateIssues(
        actorId: String,
        source: String,
        projectId: String,
        issueIds: List<String>,
        action: String,
        statusId: String? = null,
        priorityId: String? = null,
        assigneeId: String? = null,
        typeId: String? = null,
        tags: List<String> = emptyList(),
        cardColor: String? = null
    ): UiActionResult<UiBulkActionResult> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canEditProject(actorId, project.id)) {
            return UiActionResult(false, error = "Нет прав на изменение задач в этом проекте.")
        }
        val uniqueIds = issueIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (uniqueIds.isEmpty()) {
            return UiActionResult(false, error = "Выберите хотя бы одну задачу.")
        }

        val normalizedAction = action.trim().lowercase()
        val projectIssues = issues.filter { it.projectId == project.id }.associateBy(UiIssue::id)

        if (normalizedAction == "delete") {
            val toDelete = mutableSetOf<String>()
            val outcomes = uniqueIds.map { id ->
                val issue = projectIssues[id]
                if (issue == null) {
                    UiBulkActionOutcome(id, applied = false, error = "Задача не найдена в проекте.")
                } else {
                    toDelete += id
                    UiBulkActionOutcome(id, applied = true)
                }
            }
            if (toDelete.isNotEmpty()) {
                links.removeIf { it.sourceIssueId in toDelete || it.targetIssueId in toDelete }
                notifications.removeIf { it.issueId in toDelete }
                issues.forEach { if (it.parentId in toDelete) it.parentId = null }
                boards.forEach { b -> b.manualOrder.values.forEach { list -> list.removeIf { it in toDelete } } }
                canvases.forEach { cv ->
                    val removedNodeIds = cv.nodes.filter { it.kind == "task" && it.issueId in toDelete }.map { it.id }.toSet()
                    cv.nodes.removeIf { it.id in removedNodeIds }
                    cv.edges.removeIf { it.source in removedNodeIds || it.target in removedNodeIds }
                    cv.nodes.forEach { n ->
                        if (n.linkedIssueId in toDelete) {
                            n.linkedIssueId = null
                            n.issueId = null
                            n.displayAsCard = false
                        }
                    }
                }
                issues.removeIf { it.id in toDelete }
                syncDynamicBoardsForProject(project.id)
                persist()
            }
            return UiActionResult(true, data = UiBulkActionResult(normalizedAction, toDelete.size, outcomes))
        }

        when (normalizedAction) {
            "set_status" -> {
                val sid = statusId?.trim().orEmpty()
                if (project.statuses.none { it.id == sid }) {
                    return UiActionResult(false, error = "Статус не найден в проекте.")
                }
            }
            "set_priority" -> {
                val pid = priorityId?.trim().orEmpty()
                if (project.priorities.none { it.id == pid }) {
                    return UiActionResult(false, error = "Приоритет не найден в проекте.")
                }
            }
            "set_type" -> {
                val tid = typeId?.trim().orEmpty()
                if (project.issueTypes.none { it.id == tid }) {
                    return UiActionResult(false, error = "Тип задачи не найден в проекте.")
                }
            }
            "set_assignee" -> {
                val aid = assigneeId?.trim()?.takeIf { it.isNotEmpty() }
                if (aid != null && users.none { it.id == aid }) {
                    return UiActionResult(false, error = "Исполнитель не найден.")
                }
            }
            "add_tags", "remove_tags" -> {
                if (normalizeTags(tags).isEmpty()) {
                    return UiActionResult(false, error = "Укажите хотя бы один тег.")
                }
            }
            "set_card_color", "archive", "unarchive" -> Unit
            else -> return UiActionResult(false, error = "Неизвестное массовое действие: $action")
        }

        val normalizedTags = normalizeTags(tags)
        val updates = mutableListOf<Pair<UiIssue, UiIssue>>()
        val outcomes = uniqueIds.map { id ->
            val issue = projectIssues[id]
                ?: return@map UiBulkActionOutcome(id, applied = false, error = "Задача не найдена в проекте.")
            val patch: Map<String, Any?> = when (normalizedAction) {
                "set_status" -> mapOf("statusId" to statusId!!.trim())
                "set_priority" -> mapOf("priorityId" to priorityId!!.trim())
                "set_type" -> mapOf("typeId" to typeId!!.trim())
                "set_assignee" -> mapOf("assigneeId" to assigneeId?.trim()?.takeIf { it.isNotEmpty() })
                "add_tags" -> mapOf("tags" to (issue.tags + normalizedTags).distinct())
                "remove_tags" -> {
                    val drop = normalizedTags.toSet()
                    mapOf("tags" to issue.tags.filterNot { it in drop })
                }
                "set_card_color" -> mapOf("cardColor" to cardColor)
                "archive" -> mapOf("archived" to true)
                "unarchive" -> mapOf("archived" to false)
                else -> emptyMap()
            }
            val result = prepareIssueUpdate(actorId, source, project, issue, patch, emptyMap())
            val updated = result.data
            if (!result.ok || updated == null) {
                UiBulkActionOutcome(id, applied = false, error = result.error, missingFields = result.missingFields)
            } else {
                val changed = updated.history.size > issue.history.size
                if (changed) {
                    updates += issue to updated
                }
                UiBulkActionOutcome(id, applied = changed)
            }
        }
        saveIssueUpdates(actorId, updates)
        return UiActionResult(true, data = UiBulkActionResult(normalizedAction, updates.size, outcomes))
    }

    private fun prepareCardMove(
        actorId: String,
        source: String,
        project: UiProject,
        board: UiBoard,
        issue: UiIssue,
        fromColId: String,
        toCol: UiBoardColumn,
        extraFields: Map<String, Any?>
    ): UiActionResult<UiIssue> {
        val fromCol = board.columns.find { it.id == fromColId }
        if (fromCol == null || !belongsToColumn(project, issue, board, fromCol)) {
            if (belongsToColumn(project, issue, board, toCol)) return UiActionResult(true, data = issue)
            return UiActionResult(false, error = "Задача больше не находится в исходной колонке.")
        }
        if (fromCol.id == toCol.id) return UiActionResult(true, data = issue)

        val sysPatch = mutableMapOf<String, Any?>()
        val cfPatch = mutableMapOf<String, Any?>()
        extraFields.forEach { (k, v) -> if (k in systemLabels) sysPatch[k] = v else cfPatch[k] = v }

        when (board.groupBy) {
            "status" -> sysPatch["statusId"] = toCol.value
            "assignee" -> sysPatch["assigneeId"] = if (toCol.isEmptyColumn) null else toCol.value
            "priority" -> sysPatch["priorityId"] = toCol.value
            "type" -> sysPatch["typeId"] = toCol.value
            "tags" -> {
                sysPatch["tags"] = boardListMove(issue.tags, listOfNotNull(fromCol.value as? String), listOfNotNull(toCol.value as? String))
            }
            "custom_field" -> {
                val cf = project.customFields.find { it.id == board.groupFieldId }
                if (cf?.type == "computed") {
                    return UiActionResult(false, error = "Поле «${cf.name}» вычисляется автоматически по RegExp — перенос между колонками недоступен.")
                }
                board.groupFieldId?.let { fieldId ->
                    val targetValue = toCol.value.takeUnless { toCol.isEmptyColumn }
                    cfPatch[fieldId] = if (cf?.type == "multi_select") {
                        boardListMove(conditionValuesList(issue.customFields[fieldId]), listOfNotNull(fromCol.value as? String), listOfNotNull(targetValue as? String))
                    } else targetValue
                }
            }
            "regex" -> {
                return UiActionResult(false, error = "Колонки доски вычисляются автоматически по RegExp — перенос между колонками недоступен.")
            }
            "custom_rules" -> {
                if (toCol.dropActions.isEmpty() || toCol.dropActions.map { it.field }.distinct().size != toCol.dropActions.size) {
                    return UiActionResult(false, error = "Для колонки «${toCol.title}» не задано однозначное действие при переносе.")
                }
                for (act in toCol.dropActions) {
                    val sourceValue = fromCol.dropActions.find { it.field == act.field }?.value
                    val field = project.customFields.find { it.id == act.field }
                    when {
                        act.field == "tags" -> sysPatch["tags"] = boardListMove(issue.tags, conditionValuesList(sourceValue), conditionValuesList(act.value))
                        field?.type == "multi_select" -> cfPatch[field.id] = boardListMove(
                            conditionValuesList(issue.customFields[field.id]), conditionValuesList(sourceValue), conditionValuesList(act.value)
                        )
                        act.field in systemLabels -> sysPatch[act.field] = act.value
                        else -> cfPatch[act.field] = act.value
                    }
                }
            }
        }

        val res = prepareIssueUpdate(actorId, source, project, issue, sysPatch, cfPatch)
        if (!res.ok || res.data == null) return res
        if (!belongsToColumn(project, res.data, board, toCol, respectFilter = false)) {
            return UiActionResult(false, error = "Задача ${res.data.key} не соответствует условиям колонки «${toCol.title}».")
        }
        return res
    }

    @Synchronized
    fun reorderColumns(actorId: String, boardId: String, fromColId: String, toColId: String): Boolean {
        val board = boards.find { it.id == boardId } ?: return false
        if (!canAdminProject(actorId, board.projectId) || fromColId == toColId) return false
        val fromIdx = board.columns.indexOfFirst { it.id == fromColId }
        val toIdx = board.columns.indexOfFirst { it.id == toColId }
        if (fromIdx < 0 || toIdx < 0) return false
        val moved = board.columns.removeAt(fromIdx)
        board.columns.add(toIdx, moved)
        persist()
        return true
    }

    @Synchronized
    fun reorderCard(
        actorId: String,
        boardId: String,
        colId: String,
        issueId: String,
        dir: Int,
        targetIssueId: String? = null,
        placement: String? = null
    ): Boolean {
        val board = boards.find { it.id == boardId } ?: return false
        if (!canEditProject(actorId, board.projectId)) return false
        val col = board.columns.find { it.id == colId } ?: return false
        val list = getColumnIssues(actorId, board, col).map { it.id }.toMutableList()
        val idx = list.indexOf(issueId)
        if (idx < 0) return false
        if (targetIssueId == null) {
            val target = idx + dir
            if (target !in list.indices) return false
            list.add(target, list.removeAt(idx))
        } else {
            if (board.sortBy != "manual" || placement !in setOf("before", "after")) return false
            if (issueId == targetIssueId) return true
            list.removeAt(idx)
            val target = list.indexOf(targetIssueId)
            if (target < 0) return false
            val insertionIndex = if (placement == "after") target + 1 else target
            if (idx == insertionIndex) return true
            list.add(insertionIndex, issueId)
        }
        board.sortBy = "manual"
        board.manualOrder[colId] = list
        persist()
        return true
    }

    @Synchronized
    fun replaceChecklists(
        actorId: String, issueId: String, body: ReplaceChecklistsRequest, source: String, integrationId: String? = null
    ): UiIssue {
        val issue = getIssueById(issueId)?.takeIf { canAccessProject(actorId, it.projectId) }
            ?: throw NotFoundException("Задача не найдена.")
        if (!canEditProject(actorId, issue.projectId)) throw ForbiddenException("Доступно только чтение задачи.")
        if (body.expectedUpdatedAt != issue.updatedAt) throw ConflictException("Задача изменилась. Обновите карточку и повторите.")
        if (body.checklists.size > 50 || body.checklists.any { it.items.size > 300 }) {
            throw BadRequestException("Допустимо до 50 чек-листов и 300 пунктов в каждом.")
        }
        val checklistIds = mutableSetOf<String>()
        val checklists = body.checklists.mapTo(mutableListOf()) { draft ->
            val old = issue.checklists.find { it.id == draft.id }
            if (draft.id != null && (old == null || !checklistIds.add(draft.id))) {
                throw BadRequestException("Неизвестный или повторяющийся чек-лист.")
            }
            val title = draft.title.trim()
            if (title.isEmpty() || title.length > 200) throw BadRequestException("Название чек-листа должно содержать от 1 до 200 символов.")
            val itemIds = mutableSetOf<String>()
            val items = draft.items.mapTo(mutableListOf()) { item ->
                if (item.id != null && (old?.items?.none { it.id == item.id } != false || !itemIds.add(item.id))) {
                    throw BadRequestException("Неизвестный или повторяющийся пункт.")
                }
                val text = item.text.trim()
                if (text.isEmpty() || text.length > 1000) throw BadRequestException("Пункт должен содержать от 1 до 1000 символов.")
                UiChecklistItem(item.id ?: uuidStr(), text, item.done)
            }
            UiChecklist(draft.id ?: uuidStr(), title, items)
        }
        if (checklists == issue.checklists) return issue
        val updatedAt = nowIso()
        val updated = issue.copy(
            checklists = checklists, updatedAt = updatedAt,
            history = (issue.history + UiHistoryEntry(uid("h"), actorId, updatedAt, source, "checklists", "Чек-листы")).toMutableList()
        )
        val audit = integrationId?.let { IntegrationChange(actorId, source, it, "replace_checklists", "issue", issueId) }
        saveIssueUpdates(actorId, listOf(issue to updated), audit)
        return updated
    }

    @Synchronized
    fun addComment(actorId: String, issueId: String, text: String, replyToId: String? = null, auditChange: IntegrationChange? = null): UiActionResult<Unit> {
        val issue = getIssueById(issueId) ?: return UiActionResult(false, error = "Задача не найдена.")
        if (!canEditProject(actorId, issue.projectId)) return UiActionResult(false, error = "Наблюдатель не может комментировать.")
        val clean = text.trim()
        if (clean.isEmpty()) return UiActionResult(false, error = "Пустой комментарий.")
        val original = replyToId?.takeIf(String::isNotBlank)?.let { originalId ->
            issue.comments.find { it.id == originalId }
                ?: return UiActionResult(false, error = "Исходный комментарий не найден.")
        }
        val ts = nowIso()
        issue.comments += UiComment(uid("cm"), actorId, clean, ts, original?.id)
        issue.updatedAt = ts

        val replyAuthor = original?.authorId
        if (replyAuthor != null && getUser(replyAuthor)?.enabled == true && canAccessProject(replyAuthor, issue.projectId)) {
            pushNotification(actorId, replyAuthor, "reply", issue.id, "Ответ: $clean")
        }
        val mentions = Regex("(?<![\\p{L}\\p{N}_.+@-])@([a-zA-Z0-9_.-]+)").findAll(clean)
            .mapNotNull { mention ->
                val handle = mention.groupValues[1]
                users.find { it.handle.equals(handle, true) }
                    ?: users.find { it.handle.equals(handle.trimEnd('.'), true) }
            }.distinctBy { it.id }
        for (user in mentions) {
            if (user.enabled && user.id != replyAuthor && canAccessProject(user.id, issue.projectId)) {
                pushNotification(actorId, user.id, "mentioned", issue.id, clean)
            }
        }
        persist(auditChange?.copy(targetType = "comment", targetId = issue.comments.last().id))
        return UiActionResult(true)
    }

    @Synchronized
    fun createLink(actorId: String, source: String, sourceId: String, targetId: String, linkTypeId: String, auditChange: IntegrationChange? = null): UiActionResult<UiIssueLink> {
        if (sourceId == targetId) return UiActionResult(false, error = "Нельзя связать задачу с самой собой.")
        val src = getIssueById(sourceId) ?: return UiActionResult(false, error = "Задача не найдена.")
        val tgt = getIssueById(targetId) ?: return UiActionResult(false, error = "Целевая задача не найдена.")
        if (src.workspaceId != tgt.workspaceId) return UiActionResult(false, error = "Связи возможны только внутри одного пространства.")
        if (!canEditProject(actorId, src.projectId) || !canAccessProject(actorId, tgt.projectId)) {
            return UiActionResult(false, error = "Нет доступа к одной из задач.")
        }
        val lt = getProject(src.projectId)?.linkTypes?.find { it.id == linkTypeId && !it.archived }
            ?: return UiActionResult(false, error = "Выберите действующий тип связи.")
        if (links.any {
            it.linkTypeId == linkTypeId && (
                (it.sourceIssueId == sourceId && it.targetIssueId == targetId) ||
                (lt.symmetric && it.sourceIssueId == targetId && it.targetIssueId == sourceId)
            )
        }) {
            return UiActionResult(false, error = "Такая связь уже существует.")
        }
        val lnk = UiIssueLink(uid("lnk"), linkTypeId, sourceId, targetId, actorId, nowIso())
        links += lnk
        src.history += UiHistoryEntry(uid("h"), actorId, lnk.createdAt, source, "link", "Связь", null, "${lt.forwardLabel} ${tgt.key}", tgt.id)
        persist(auditChange?.copy(targetType = "link", targetId = lnk.id))
        return UiActionResult(true, data = lnk)
    }

    @Synchronized
    fun deleteVisibleLink(actorId: String, linkId: String, allowedWorkspaces: Set<String>? = null, auditChange: IntegrationChange? = null, allowedProjects: Set<String>? = null): UiActionResult<Unit> {
        val link = links.find { it.id == linkId }
        val source = link?.let { getIssueById(it.sourceIssueId) }
        val target = link?.let { getIssueById(it.targetIssueId) }
        if (link == null || source == null || target == null ||
            (allowedWorkspaces != null && (source.workspaceId !in allowedWorkspaces || target.workspaceId !in allowedWorkspaces)) ||
            (allowedProjects != null && (source.projectId !in allowedProjects || target.projectId !in allowedProjects)) ||
            !canEditProject(actorId, source.projectId) || !canAccessProject(actorId, target.projectId)
        ) {
            return UiActionResult(false, error = "Связь не найдена или недоступна.")
        }
        links.remove(link)
        persist(auditChange)
        return UiActionResult(true)
    }

    fun visibleNotifications(userId: String): List<UiNotificationView> =
        notifications.filter { it.recipientId == userId }.map { n ->
            val iss = getIssueById(n.issueId)
            val accessible = iss != null && canAccessProject(userId, iss.projectId)
            UiNotificationView(
                id = n.id,
                type = n.type,
                accessible = accessible,
                issueKey = if (accessible) iss?.key else null,
                issueId = if (accessible) iss?.id else null,
                issueTitle = if (accessible) iss!!.title else "Доступ к задаче ограничен",
                preview = if (accessible) n.preview else "Доступ к задаче отозван. Содержимое скрыто.",
                actorName = if (accessible) getUser(n.actorId)?.name else null,
                read = n.read,
                createdAt = n.createdAt
            )
        }

    @Synchronized
    fun createProjectFromTemplate(
        actorId: String,
        workspaceId: String,
        templateId: String,
        name: String,
        key: String,
        description: String,
        isPrivate: Boolean,
        slug: String? = null
    ): UiActionResult<UiProject> {
        if (!canAdminWorkspace(actorId, workspaceId)) return UiActionResult(false, error = "Нужны права администратора пространства.")
        val ws = getWorkspace(workspaceId) ?: return UiActionResult(false, error = "Пространство не найдено.")
        val tpl = ws.templates.find { it.id == templateId } ?: return UiActionResult(false, error = "Шаблон не найден.")
        val cleanKey = key.trim().uppercase().replace(Regex("[^A-Z0-9]"), "").take(6)
        if (cleanKey.isBlank()) return UiActionResult(false, error = "Укажите ключ проекта.")
        if (projects.any { it.workspaceId == ws.id && it.key == cleanKey }) return UiActionResult(false, error = "Ключ $cleanKey уже занят.")

        val cleanName = name.trim().ifBlank { cleanKey }
        val requestedSlug = slug?.let { transliterateSlug(it) }.orEmpty()
        val baseSlug = when {
            requestedSlug.isNotBlank() -> requestedSlug
            else -> transliterateSlug(cleanName).ifBlank { projectSlug(ws.slug, cleanKey) }
        }
        val resolvedSlug = availableProjectSlug(baseSlug, projects.map { it.slug }.toSet())
        val nextSortOrder = (projects.filter { it.workspaceId == ws.id }.maxOfOrNull { it.sortOrder } ?: -1) + 1

        val proj = UiProject(
            id = uuidStr(),
            workspaceId = ws.id,
            key = cleanKey,
            name = cleanName,
            description = description.trim(),
            isPrivate = isPrivate,
            members = mutableListOf(UiProjectMember(actorId, "project_admin")),
            statuses = tpl.statuses.map { it.copy() }.toMutableList(),
            priorities = tpl.priorities.map { it.copy() }.toMutableList(),
            issueTypes = tpl.issueTypes.map { it.copy(transitions = it.transitions.toMutableList()) }.toMutableList(),
            customFields = tpl.customFields.map { it.copy(options = it.options.toMutableList()) }.toMutableList(),
            linkTypes = tpl.linkTypes.map { it.copy() }.toMutableList(),
            nextIssueNumber = 1,
            slug = resolvedSlug,
            sortOrder = nextSortOrder
        )
        projects += proj
        boards += UiBoard(
            id = uid("brd"),
            projectId = proj.id,
            name = "По статусам",
            groupBy = "status",
            columns = proj.statuses.filter { !it.archived }.map { UiBoardColumn(uid("col"), it.name, it.id) }.toMutableList()
        )
        persist()
        return UiActionResult(true, data = proj)
    }

    @Synchronized
    fun saveProjectAsTemplate(
        actorId: String,
        projectId: String,
        name: String,
        description: String
    ): UiActionResult<UiProjectTemplate> {
        val proj = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminWorkspace(actorId, proj.workspaceId)) {
            return UiActionResult(false, error = "Нужны права администратора пространства.")
        }
        val ws = getWorkspace(proj.workspaceId) ?: return UiActionResult(false, error = "Пространство не найдено.")
        val cleanName = name.trim()
        if (cleanName.isBlank()) return UiActionResult(false, error = "Укажите название шаблона.")

        val tpl = UiProjectTemplate(
            id = uid("tpl"),
            name = cleanName.take(120),
            description = description.trim().take(400),
            statuses = proj.statuses.map { it.copy() },
            priorities = proj.priorities.map { it.copy() },
            issueTypes = proj.issueTypes.map {
                it.copy(
                    allowedChildTypeIds = it.allowedChildTypeIds.toMutableList(),
                    transitions = it.transitions.map { tr -> tr.copy(requiredFieldIds = tr.requiredFieldIds.toMutableList()) }.toMutableList(),
                    requiredOnCreate = it.requiredOnCreate.toMutableList()
                )
            },
            customFields = proj.customFields.map {
                it.copy(
                    options = it.options.map { opt -> opt.copy() }.toMutableList(),
                    applicableTypeIds = it.applicableTypeIds.toMutableList()
                )
            },
            linkTypes = proj.linkTypes.map { it.copy() }
        )
        ws.templates += tpl
        persist()
        return UiActionResult(true, data = tpl)
    }

    @Synchronized
    fun createWorkspaceTemplate(
        actorId: String,
        workspaceId: String,
        name: String,
        description: String,
        baseTemplateId: String?
    ): UiActionResult<UiProjectTemplate> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Нужны права администратора пространства.")
        }
        val ws = getWorkspace(workspaceId) ?: return UiActionResult(false, error = "Пространство не найдено.")
        val cleanName = name.trim()
        if (cleanName.isBlank()) return UiActionResult(false, error = "Укажите название шаблона.")

        val tpl = if (baseTemplateId == "__blank") {
            UiProjectTemplate(
                id = uid("tpl"),
                name = cleanName.take(120),
                description = description.trim().take(400),
                statuses = listOf(
                    UiStatus("st-todo", "К выполнению", "#64748b", "todo", 0),
                    UiStatus("st-in-progress", "В работе", "#3b82f6", "in_progress", 1),
                    UiStatus("st-done", "Готово", "#22c55e", "done", 2)
                ),
                priorities = listOf(
                    UiPriority("pr-low", "Низкий", 0),
                    UiPriority("pr-normal", "Обычный", 1),
                    UiPriority("pr-high", "Высокий", 2)
                ),
                issueTypes = listOf(
                    UiIssueType(
                        id = "type-task",
                        name = "Задача",
                        color = "#3b82f6",
                        initialStatusId = "st-todo",
                        allowedChildTypeIds = mutableListOf(),
                        transitions = mutableListOf(
                            UiTransition("st-todo", "st-in-progress"),
                            UiTransition("st-in-progress", "st-done"),
                            UiTransition("st-in-progress", "st-todo"),
                            UiTransition("st-done", "st-in-progress")
                        )
                    )
                ),
                customFields = emptyList(),
                linkTypes = listOf(
                    UiLinkType("lt-relates", "Связь", "связана с", "связана с", true)
                )
            )
        } else {
            val base = ws.templates.find { it.id == baseTemplateId } ?: ws.templates.firstOrNull() ?: defaultTemplates().first()
            UiProjectTemplate(
                id = uid("tpl"),
                name = cleanName.take(120),
                description = description.trim().take(400),
                statuses = base.statuses.map { it.copy() },
                priorities = base.priorities.map { it.copy() },
                issueTypes = base.issueTypes.map {
                    it.copy(
                        allowedChildTypeIds = it.allowedChildTypeIds.toMutableList(),
                        transitions = it.transitions.map { tr -> tr.copy(requiredFieldIds = tr.requiredFieldIds.toMutableList()) }.toMutableList(),
                        requiredOnCreate = it.requiredOnCreate.toMutableList()
                    )
                },
                customFields = base.customFields.map {
                    it.copy(
                        options = it.options.map { opt -> opt.copy() }.toMutableList(),
                        applicableTypeIds = it.applicableTypeIds.toMutableList()
                    )
                },
                linkTypes = base.linkTypes.map { it.copy() }
            )
        }
        ws.templates += tpl
        persist()
        return UiActionResult(true, data = tpl)
    }

    @Synchronized
    fun updateWorkspaceTemplate(
        actorId: String,
        workspaceId: String,
        templateId: String,
        name: String,
        description: String,
        statuses: List<UiStatus>? = null,
        priorities: List<UiPriority>? = null,
        issueTypes: List<UiIssueType>? = null,
        customFields: List<UiCustomField>? = null,
        linkTypes: List<UiLinkType>? = null
    ): UiActionResult<UiProjectTemplate> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Нужны права администратора пространства.")
        }
        val ws = getWorkspace(workspaceId) ?: return UiActionResult(false, error = "Пространство не найдено.")
        val idx = ws.templates.indexOfFirst { it.id == templateId }
        if (idx < 0) return UiActionResult(false, error = "Шаблон не найден.")
        val cleanName = name.trim()
        if (cleanName.isBlank()) return UiActionResult(false, error = "Укажите название шаблона.")

        val current = ws.templates[idx]
        val nextStatuses = statuses?.mapIndexed { i, s ->
            s.copy(
                id = s.id.trim().ifBlank { uid("st") },
                name = s.name.trim().ifBlank { "Статус ${i + 1}" },
                color = s.color.trim().ifBlank { "#64748b" },
                category = s.category.takeIf { it in setOf("todo", "in_progress", "done") } ?: "in_progress",
                order = i
            )
        } ?: current.statuses
        if (nextStatuses.isEmpty()) return UiActionResult(false, error = "В шаблоне должен быть хотя бы один статус.")
        val validStatusIds = nextStatuses.map { it.id }.toSet()
        val firstStatusId = nextStatuses.first().id

        val nextPriorities = priorities?.mapIndexed { i, p ->
            p.copy(
                id = p.id.trim().ifBlank { uid("pr") },
                name = p.name.trim().ifBlank { "Приоритет ${i + 1}" },
                order = i
            )
        } ?: current.priorities
        if (nextPriorities.isEmpty()) return UiActionResult(false, error = "В шаблоне должен быть хотя бы один приоритет.")

        val nextTypes = issueTypes?.map { t ->
            t.copy(
                id = t.id.trim().ifBlank { uid("type") },
                name = t.name.trim().ifBlank { "Тип" },
                color = t.color.trim().ifBlank { "#3b82f6" },
                initialStatusId = t.initialStatusId.takeIf { it in validStatusIds } ?: firstStatusId,
                allowedChildTypeIds = t.allowedChildTypeIds.distinct().toMutableList(),
                transitions = t.transitions
                    .filter { it.fromStatusId in validStatusIds && it.toStatusId in validStatusIds && it.fromStatusId != it.toStatusId }
                    .distinctBy { "${it.fromStatusId}:${it.toStatusId}" }
                    .map { tr -> tr.copy(requiredFieldIds = tr.requiredFieldIds.distinct().toMutableList()) }
                    .toMutableList(),
                requiredOnCreate = t.requiredOnCreate.distinct().toMutableList()
            )
        } ?: current.issueTypes
        if (nextTypes.isEmpty()) return UiActionResult(false, error = "В шаблоне должен быть хотя бы один тип задачи.")
        val validTypeIds = nextTypes.map { it.id }.toSet()
        val sanitizedTypes = nextTypes.map { t ->
            t.copy(allowedChildTypeIds = t.allowedChildTypeIds.filter { it in validTypeIds })
        }

        val nextFields = customFields?.map { f ->
            f.copy(
                id = f.id.trim().ifBlank { uid("cf") },
                name = f.name.trim().ifBlank { "Поле" },
                description = f.description.trim(),
                options = f.options.map { opt ->
                    opt.copy(
                        id = opt.id.trim().ifBlank { uid("opt") },
                        label = opt.label.trim().ifBlank { "Вариант" }
                    )
                }.toMutableList(),
                applicableTypeIds = f.applicableTypeIds.filter { it in validTypeIds }.distinct().toMutableList()
            )
        } ?: current.customFields

        val nextLinkTypes = linkTypes?.map { lt ->
            val ltName = lt.name.trim().ifBlank { "Связь" }
            lt.copy(
                id = lt.id.trim().ifBlank { uid("lt") },
                name = ltName,
                forwardLabel = lt.forwardLabel.trim().ifBlank { ltName.lowercase() },
                inverseLabel = if (lt.symmetric) lt.forwardLabel.trim().ifBlank { ltName.lowercase() } else lt.inverseLabel.trim().ifBlank { ltName.lowercase() }
            )
        } ?: current.linkTypes

        val updated = current.copy(
            name = cleanName.take(120),
            description = description.trim().take(400),
            statuses = nextStatuses,
            priorities = nextPriorities,
            issueTypes = sanitizedTypes,
            customFields = nextFields,
            linkTypes = nextLinkTypes
        )
        ws.templates[idx] = updated
        persist()
        return UiActionResult(true, data = updated)
    }

    @Synchronized
    fun deleteWorkspaceTemplate(
        actorId: String,
        workspaceId: String,
        templateId: String
    ): UiActionResult<Boolean> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Нужны права администратора пространства.")
        }
        val ws = getWorkspace(workspaceId) ?: return UiActionResult(false, error = "Пространство не найдено.")
        if (ws.templates.size <= 1) {
            return UiActionResult(false, error = "В пространстве должен остаться хотя бы один шаблон.")
        }
        val removed = ws.templates.removeIf { it.id == templateId }
        if (!removed) return UiActionResult(false, error = "Шаблон не найден.")
        persist()
        return UiActionResult(true, data = true)
    }

    // --- Invitations & Workspace Ownership Transfer ---
    fun visibleInvitations(actorId: String, workspaceId: String): List<UiInvitation> {
        if (workspaceId.isBlank() || !canAdminWorkspace(actorId, workspaceId)) return emptyList()
        return invitations.filter { it.workspaceId == workspaceId }.sortedByDescending { it.createdAt }
    }

    @Synchronized
    fun createInvitation(
        actorId: String,
        workspaceId: String,
        email: String,
        role: String,
        expiresInDays: Int = 7
    ): UiActionResult<UiInvitation> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Нужны права администратора пространства.")
        }
        getWorkspace(workspaceId) ?: return UiActionResult(false, error = "Пространство не найдено.")
        val cleanEmail = email.trim().lowercase()
        if (!cleanEmail.contains("@") || cleanEmail.length < 5) {
            return UiActionResult(false, error = "Укажите корректный email приглашаемого.")
        }
        val cleanRole = role.trim().lowercase().ifBlank { "member" }
        if (cleanRole !in setOf("workspace_admin", "member", "viewer")) {
            return UiActionResult(false, error = "Недопустимая роль приглашения.")
        }
        val now = Instant.now()
        val exp = now.plus(expiresInDays.coerceIn(1, 90).toLong(), ChronoUnit.DAYS)
        val token = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "").take(12)
        val inv = UiInvitation(
            id = uuidStr(),
            workspaceId = workspaceId,
            email = cleanEmail,
            role = cleanRole,
            token = token,
            status = "pending",
            invitedById = actorId,
            expiresAt = exp.toString(),
            createdAt = now.toString()
        )
        invitations.add(0, inv)
        persist()
        return UiActionResult(true, data = inv)
    }

    @Synchronized
    fun revokeInvitation(actorId: String, workspaceId: String, invitationId: String): UiActionResult<UiInvitation> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Нужны права администратора пространства.")
        }
        val inv = invitations.find { it.id == invitationId && it.workspaceId == workspaceId }
            ?: return UiActionResult(false, error = "Приглашение не найдено.")
        if (inv.status != "pending") {
            return UiActionResult(false, error = "Можно отозвать только активное приглашение.")
        }
        inv.status = "revoked"
        persist()
        return UiActionResult(true, data = inv)
    }

    fun getInvitationDetails(actorId: String, token: String): UiActionResult<UiInvitationDetails> {
        val inv = invitations.find { it.token == token }
            ?: return UiActionResult(false, error = "Приглашение не найдено или ссылка устарела.")
        val ws = getWorkspace(inv.workspaceId)
            ?: return UiActionResult(false, error = "Пространство по этому приглашению больше не существует.")
        val actor = getUser(actorId)
            ?: return UiActionResult(false, error = "Пользователь не найден.")
        val inviter = getUser(inv.invitedById)
        val expired = Instant.now().isAfter(Instant.parse(inv.expiresAt))
        val emailMatches = actor.email.equals(inv.email, ignoreCase = true)
        return UiActionResult(
            true,
            data = UiInvitationDetails(
                id = inv.id,
                workspaceId = ws.id,
                workspaceName = ws.name,
                email = inv.email,
                role = inv.role,
                status = inv.status,
                invitedByName = inviter?.name ?: "Администратор",
                expiresAt = inv.expiresAt,
                createdAt = inv.createdAt,
                expired = expired,
                emailMatches = emailMatches,
                currentUserEmail = actor.email
            )
        )
    }

    @Synchronized
    fun acceptInvitation(actorId: String, token: String): UiActionResult<UiWorkspace> {
        val inv = invitations.find { it.token == token }
            ?: return UiActionResult(false, error = "Приглашение не найдено.")
        val ws = getWorkspace(inv.workspaceId)
            ?: return UiActionResult(false, error = "Пространство не найдено.")
        val actor = getUser(actorId)
            ?: return UiActionResult(false, error = "Пользователь не найден.")
        if (inv.status == "revoked") {
            return UiActionResult(false, error = "Это приглашение было отозвано администратором.")
        }
        if (inv.status == "accepted") {
            return UiActionResult(false, error = "Это приглашение уже было принято ранее.")
        }
        if (Instant.now().isAfter(Instant.parse(inv.expiresAt))) {
            return UiActionResult(false, error = "Срок действия приглашения истёк.")
        }
        if (!actor.email.equals(inv.email, ignoreCase = true)) {
            return UiActionResult(
                false,
                error = "Приглашение выписано для ${inv.email}, а вы вошли как ${actor.email}."
            )
        }
        val existingMember = ws.members.find { it.userId == actorId }
        if (existingMember == null) {
            ws.members += UiWorkspaceMember(actorId, inv.role)
        } else if (existingMember.role != "workspace_owner") {
            existingMember.role = inv.role
        }
        inv.status = "accepted"
        persist()
        return UiActionResult(true, data = ws)
    }

    @Synchronized
    fun transferWorkspaceOwnership(
        actorId: String,
        workspaceId: String,
        newOwnerUserId: String
    ): UiActionResult<UiWorkspace> {
        val ws = getWorkspace(workspaceId) ?: return UiActionResult(false, error = "Пространство не найдено.")
        if (ws.ownerId != actorId) {
            return UiActionResult(false, error = "Передать владение пространством может только текущий владелец.")
        }
        if (newOwnerUserId.isBlank() || newOwnerUserId == actorId) {
            return UiActionResult(false, error = "Выберите другого участника пространства.")
        }
        val targetUser = getUser(newOwnerUserId)
            ?: return UiActionResult(false, error = "Пользователь не найден.")
        if (!targetUser.enabled) {
            return UiActionResult(false, error = "Нельзя передать владение заблокированной учётной записи.")
        }
        val targetMember = ws.members.find { it.userId == newOwnerUserId }
            ?: return UiActionResult(false, error = "Новый владелец должен быть существующим участником пространства.")
        val oldOwnerMember = ws.members.find { it.userId == actorId }
        if (oldOwnerMember != null) {
            oldOwnerMember.role = "workspace_admin"
        } else {
            ws.members += UiWorkspaceMember(actorId, "workspace_admin")
        }
        targetMember.role = "workspace_owner"
        ws.ownerId = newOwnerUserId
        persist()
        return UiActionResult(true, data = ws)
    }

    private fun signJwt(
        tokenId: String,
        subject: String,
        audience: String,
        workspaceIds: List<String>,
        operations: List<String>,
        issuedAt: Instant,
        expiresAt: Instant,
        projectIds: List<String>? = null
    ): String {
        val b64 = Base64.getUrlEncoder().withoutPadding()
        val headerJson = """{"alg":"HS256","typ":"JWT"}"""
        val wsJson = workspaceIds.joinToString(",") { "\"${it.replace("\"", "")}\"" }
        val projectScope = projectIds?.joinToString(prefix = ",\"project_ids\":[", postfix = "]") { "\"$it\"" }.orEmpty()
        val scope = operations.joinToString(" ")
        val payloadJson = """{"jti":"$tokenId","iss":"ultasker","sub":"$subject","aud":"$audience","workspace_ids":[$wsJson]$projectScope,"scope":"$scope","iat":${issuedAt.epochSecond},"exp":${expiresAt.epochSecond}}"""
        val signingInput = "${b64.encodeToString(headerJson.toByteArray(Charsets.UTF_8))}.${b64.encodeToString(payloadJson.toByteArray(Charsets.UTF_8))}"
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(jwtSigningSecret, "HmacSHA256"))
        val sig = b64.encodeToString(mac.doFinal(signingInput.toByteArray(Charsets.UTF_8)))
        return "$signingInput.$sig"
    }

    @Synchronized
    fun issueToken(actorId: String, workspaceId: String, name: String, channel: String, profile: String, days: Int, projectIds: List<String>? = null): UiActionResult<UiToken> {
        if (getUser(actorId)?.enabled != true || getWorkspaceRole(actorId, workspaceId) == null) {
            return UiActionResult(false, error = "Пространство не найдено или недоступно.")
        }
        if (channel !in setOf("REST API", "MCP") || profile !in setOf("read_only", "admin", "scoped_workspace")) {
            return UiActionResult(false, error = "Неизвестный канал или профиль токена.")
        }
        if (profile == "admin" && !canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Административный токен может выпустить только администратор пространства.")
        }
        val scopedProjects = projectIds?.distinct()?.sorted()
        if (scopedProjects != null && (scopedProjects.isEmpty() || scopedProjects.any { projectId ->
            getProject(projectId)?.workspaceId != workspaceId || !canAccessProject(actorId, projectId)
        })) return UiActionResult(false, error = "Выберите доступные проекты этого пространства.")
        val ops = when (profile) {
            "read_only" -> listOf("issues:read", "boards:read", "search:read")
            "admin" -> listOf("issues:read", "issues:write", "comments:write", "links:write", "workspace:admin")
            else -> listOf("issues:read", "issues:write", "comments:write", "links:write")
        }
        val id = uid("tok")
        val now = Instant.now()
        val exp = now.plus(days.coerceIn(1, 365).toLong(), ChronoUnit.DAYS)
        val aud = if (channel == "MCP") mcpAudience else REST_TOKEN_AUDIENCE
        val user = getUser(actorId)
        val jwt = signJwt(
            tokenId = id,
            subject = user?.handle ?: actorId,
            audience = aud,
            workspaceIds = listOf(workspaceId),
            operations = ops,
            issuedAt = now,
            expiresAt = exp,
            projectIds = scopedProjects
        )
        val tok = UiToken(
            id = id,
            name = name.trim().ifBlank { "Новый токен" },
            channel = channel,
            profile = profile,
            subjectUserId = actorId,
            workspaceIds = listOf(workspaceId),
            operations = ops,
            audience = aud,
            createdAt = now.toString(),
            expiresAt = exp.toString(),
            tokenValue = jwt,
            projectIds = scopedProjects
        )
        tokens.add(0, tok)
        persist(IntegrationChange(actorId, tok.channel, tok.id, "issue_token", "integration", tok.id))
        return UiActionResult(true, data = tok)
    }

    private fun invalidBoardColumns(project: UiProject, columns: List<UiBoardColumn>): String? {
        if (columns.isEmpty()) return "Добавьте хотя бы одну колонку."
        val ids = columns.map { it.id }.filter(String::isNotBlank)
        if (ids.distinct().size != ids.size) return "Идентификаторы колонок должны быть уникальными."
        for (column in columns) {
            val actions = column.dropActions
            if (actions.map { it.field }.distinct().size != actions.size) return "Укажите только одно действие на поле."
            for (action in actions) {
                val value = action.value
                val field = project.customFields.find { it.id == action.field && !it.archived && it.type != "computed" }
                val valid = when (action.field) {
                    "statusId" -> project.statuses.any { it.id == value && !it.archived }
                    "priorityId" -> project.priorities.any { it.id == value && !it.archived }
                    "typeId" -> project.issueTypes.any { it.id == value && !it.archived }
                    "assigneeId" -> value == null || value == "" || (value is String && canAccessProject(value, project.id))
                    "tags" -> value is List<*> && value.all { it is String }
                    else -> field != null && isValidFieldValue(project, field, value)
                }
                if (!valid) return "Недопустимое действие в колонке «${column.title}»."
            }
        }
        return null
    }

    @Synchronized
    fun createBoard(
        actorId: String,
        projectId: String,
        name: String,
        groupBy: String,
        groupFieldId: String?,
        columns: List<UiBoardColumn>? = null,
        filterMatchMode: String? = null,
        filterConditions: List<UiBoardCondition>? = null,
        groupRegexSource: String? = null,
        groupRegexPattern: String? = null,
        groupRegexIndex: Int? = null
    ): UiActionResult<UiBoard> {
        val proj = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Только администратор проекта может создавать доски.")
        if (groupBy == "custom_field" && proj.customFields.none { it.id == groupFieldId && !it.archived }) {
            return UiActionResult(false, error = "Выберите активное поле для группировки.")
        }
        val cleanRegexSource = if (groupBy == "regex") (groupRegexSource?.trim()?.ifBlank { "title" } ?: "title") else null
        val cleanRegexPattern = if (groupBy == "regex") groupRegexPattern?.trim()?.takeIf { it.isNotBlank() } else null
        val cleanRegexIndex = (groupRegexIndex ?: 1).coerceAtLeast(0)
        if (groupBy == "regex") {
            if (cleanRegexPattern == null) return UiActionResult(false, error = "Укажите регулярное выражение для генерации колонок.")
            try { Regex(cleanRegexPattern) } catch (ex: Exception) {
                return UiActionResult(false, error = "Некорректное регулярное выражение: ${ex.message}")
            }
        }
        val cleanFilterMode = if (filterMatchMode == "any") "any" else "all"
        val cleanFilters = filterConditions.orEmpty().filter { it.field.isNotBlank() }.toMutableList()
        if (groupBy == "custom_rules" && columns != null) {
            invalidBoardColumns(proj, columns)?.let { return UiActionResult(false, error = it) }
        }
        val cols = if (groupBy == "custom_rules" && !columns.isNullOrEmpty()) {
            columns.map { col ->
                col.copy(
                    id = col.id.ifBlank { uid("col") },
                    title = col.title.trim().ifBlank { "Колонка" },
                    matchMode = if (col.matchMode == "any") "any" else "all"
                )
            }.toMutableList()
        } else {
            buildColumnsForGrouping(
                proj, groupBy, groupFieldId, emptyList(), cleanFilters, cleanFilterMode,
                cleanRegexSource, cleanRegexPattern, cleanRegexIndex
            )
        }
        val nextBoardOrder = (boards.filter { it.projectId == proj.id }.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val brd = UiBoard(
            id = uid("brd"),
            projectId = proj.id,
            name = name.trim().ifBlank { "Новая доска" },
            groupBy = groupBy,
            groupFieldId = if (groupBy == "custom_field") groupFieldId else null,
            columns = cols,
            filterMatchMode = cleanFilterMode,
            filterConditions = cleanFilters,
            groupRegexSource = cleanRegexSource,
            groupRegexPattern = cleanRegexPattern,
            groupRegexIndex = cleanRegexIndex,
            sortOrder = nextBoardOrder
        )
        boards += brd
        persist()
        return UiActionResult(true, data = brd)
    }

    @Synchronized
    fun updateBoard(
        actorId: String,
        boardId: String,
        name: String? = null,
        groupBy: String? = null,
        groupFieldId: String? = null,
        columns: List<UiBoardColumn>? = null,
        sortBy: String? = null,
        visibleFields: List<String>? = null,
        filterMatchMode: String? = null,
        filterConditions: List<UiBoardCondition>? = null,
        groupRegexSource: String? = null,
        groupRegexPattern: String? = null,
        groupRegexIndex: Int? = null
    ): UiActionResult<UiBoard> {
        val board = boards.find { it.id == boardId } ?: return UiActionResult(false, error = "Доска не найдена.")
        val proj = getProject(board.projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAccessProject(actorId, proj.id)) return UiActionResult(false, error = "Нет доступа к проекту.")

        val changingStructure =
            name != null || groupBy != null || groupFieldId != null || columns != null ||
                filterMatchMode != null || filterConditions != null ||
                groupRegexSource != null || groupRegexPattern != null || groupRegexIndex != null
        if (changingStructure && !canAdminProject(actorId, proj.id)) {
            return UiActionResult(false, error = "Изменять группировку и колонки может только администратор проекта.")
        }

        val cleanName = name?.trim()
        if (cleanName != null && cleanName.isBlank()) return UiActionResult(false, error = "Название доски не может быть пустым.")

        val targetGroupBy = groupBy ?: board.groupBy
        val targetFieldId = if (targetGroupBy == "custom_field") (groupFieldId ?: board.groupFieldId) else null
        if (targetGroupBy == "custom_field" && proj.customFields.none { it.id == targetFieldId && !it.archived }) {
            return UiActionResult(false, error = "Выберите активное поле для группировки.")
        }

        val targetRegexSource = if (targetGroupBy == "regex") (groupRegexSource ?: board.groupRegexSource ?: "title").trim().ifBlank { "title" } else null
        val targetRegexPattern = if (targetGroupBy == "regex") (groupRegexPattern ?: board.groupRegexPattern)?.trim()?.takeIf { it.isNotBlank() } else null
        val targetRegexIndex = if (targetGroupBy == "regex") (groupRegexIndex ?: board.groupRegexIndex).coerceAtLeast(0) else 1
        if (targetGroupBy == "regex") {
            if (targetRegexPattern == null) return UiActionResult(false, error = "Укажите регулярное выражение для генерации колонок.")
            try { Regex(targetRegexPattern) } catch (ex: Exception) {
                return UiActionResult(false, error = "Некорректное регулярное выражение: ${ex.message}")
            }
        }

        val regexChanged = targetRegexSource != board.groupRegexSource ||
            targetRegexPattern != board.groupRegexPattern ||
            targetRegexIndex != board.groupRegexIndex
        val groupingChanged = targetGroupBy != board.groupBy || targetFieldId != board.groupFieldId || regexChanged

        if (targetGroupBy == "custom_rules" && columns != null) {
            invalidBoardColumns(proj, columns)?.let { return UiActionResult(false, error = it) }
        }

        cleanName?.let { board.name = it }

        val filtersChanged = filterMatchMode != null || filterConditions != null
        if (filterMatchMode != null) {
            board.filterMatchMode = if (filterMatchMode == "any") "any" else "all"
        }
        if (filterConditions != null) {
            board.filterConditions.clear()
            board.filterConditions.addAll(filterConditions.filter { it.field.isNotBlank() })
        }

        board.groupBy = targetGroupBy
        board.groupFieldId = targetFieldId
        board.groupRegexSource = targetRegexSource
        board.groupRegexPattern = targetRegexPattern
        board.groupRegexIndex = targetRegexIndex

        if (targetGroupBy == "custom_rules") {
            if (columns != null) {
                val sanitized = columns.map { col ->
                    col.copy(
                        id = col.id.ifBlank { uid("col") },
                        title = col.title.trim().ifBlank { "Колонка" },
                        matchMode = if (col.matchMode == "any") "any" else "all"
                    )
                }
                board.columns.clear()
                board.columns.addAll(sanitized)
            } else if (groupingChanged) {
                val rebuilt = buildColumnsForGrouping(proj, targetGroupBy, null, emptyList(), board.filterConditions, board.filterMatchMode)
                board.columns.clear()
                board.columns.addAll(rebuilt)
            }
        } else if (groupingChanged || filtersChanged) {
            val existing = if (groupingChanged) emptyList() else board.columns
            val rebuilt = buildColumnsForGrouping(
                proj, targetGroupBy, targetFieldId, existing, board.filterConditions, board.filterMatchMode,
                targetRegexSource, targetRegexPattern, targetRegexIndex
            )
            board.columns.clear()
            board.columns.addAll(rebuilt)
            if (groupingChanged) board.manualOrder.clear()
        }

        board.manualOrder.keys.retainAll(board.columns.map { it.id }.toSet())
        sortBy?.let { board.sortBy = it }
        visibleFields?.let {
            board.visibleFields.clear()
            board.visibleFields.addAll(it)
        }
        persist()
        return UiActionResult(true, data = board)
    }

    // --- Deletions ---
    @Synchronized
    fun deleteWorkspace(actorId: String, workspaceId: String): UiActionResult<Unit> {
        val ws = getWorkspace(workspaceId) ?: return UiActionResult(false, error = "Пространство не найдено.")
        if (ws.ownerId != actorId) {
            return UiActionResult(false, error = "Удалить пространство может только его владелец.")
        }
        val projIds = projects.filter { it.workspaceId == workspaceId }.map { it.id }.toSet()
        val issIds = issues.filter { it.workspaceId == workspaceId || it.projectId in projIds }.map { it.id }.toSet()
        links.removeIf { it.sourceIssueId in issIds || it.targetIssueId in issIds }
        notifications.removeIf { it.issueId in issIds }
        issues.removeIf { it.id in issIds }
        boards.removeIf { it.projectId in projIds }
        canvases.removeIf { it.projectId in projIds }
        projects.removeIf { it.id in projIds }
        tokens.removeIf { workspaceId in it.workspaceIds }
        invitations.removeIf { it.workspaceId == workspaceId }
        workspaces.removeIf { it.id == workspaceId }
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun deleteProject(actorId: String, projectId: String): UiActionResult<Unit> {
        getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) {
            return UiActionResult(false, error = "Удалить проект может только администратор проекта или пространства.")
        }
        val issIds = issues.filter { it.projectId == projectId }.map { it.id }.toSet()
        links.removeIf { it.sourceIssueId in issIds || it.targetIssueId in issIds }
        notifications.removeIf { it.issueId in issIds }
        issues.removeIf { it.id in issIds }
        boards.removeIf { it.projectId == projectId }
        canvases.removeIf { it.projectId == projectId }
        projects.removeIf { it.id == projectId }
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun deleteBoard(actorId: String, boardId: String): UiActionResult<Unit> {
        val board = boards.find { it.id == boardId } ?: return UiActionResult(false, error = "Доска не найдена.")
        if (!canAdminProject(actorId, board.projectId)) {
            return UiActionResult(false, error = "Удалить доску может только администратор проекта.")
        }
        boards.removeIf { it.id == boardId }
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun deleteCanvas(actorId: String, canvasId: String): UiActionResult<Unit> {
        val cv = canvases.find { it.id == canvasId } ?: return UiActionResult(false, error = "Холст не найден.")
        if (!canEditProject(actorId, cv.projectId)) {
            return UiActionResult(false, error = "Недостаточно прав для удаления холста.")
        }
        canvases.removeIf { it.id == canvasId }
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun deleteIssue(actorId: String, issueId: String, auditChange: IntegrationChange? = null): UiActionResult<Unit> {
        val issue = getIssueById(issueId) ?: return UiActionResult(false, error = "Задача не найдена.")
        if (!canEditProject(actorId, issue.projectId)) {
            return UiActionResult(false, error = "Недостаточно прав для удаления задачи.")
        }
        links.removeIf { it.sourceIssueId == issueId || it.targetIssueId == issueId }
        notifications.removeIf { it.issueId == issueId }
        issues.forEach { if (it.parentId == issueId) it.parentId = null }
        boards.forEach { b -> b.manualOrder.values.forEach { list -> list.remove(issueId) } }
        canvases.forEach { cv ->
            val removedNodeIds = cv.nodes.filter { it.kind == "task" && it.issueId == issueId }.map { it.id }.toSet()
            cv.nodes.removeIf { it.id in removedNodeIds }
            cv.edges.removeIf { it.source in removedNodeIds || it.target in removedNodeIds }
            cv.nodes.forEach { n ->
                if (n.linkedIssueId == issueId) {
                    n.linkedIssueId = null
                    n.issueId = null
                    n.displayAsCard = false
                }
            }
        }
        issues.removeIf { it.id == issueId }
        syncDynamicBoardsForProject(issue.projectId)
        persist(auditChange)
        return UiActionResult(true)
    }

    @Synchronized
    fun editComment(actorId: String, issueId: String, commentId: String, text: String, auditChange: IntegrationChange? = null): UiActionResult<UiComment> {
        val issue = getIssueById(issueId) ?: return UiActionResult(false, error = "Задача не найдена.")
        if (!canEditProject(actorId, issue.projectId)) throw ForbiddenException("Доступно только чтение задачи.")
        val comment = issue.comments.find { it.id == commentId } ?: throw NotFoundException("Комментарий не найден.")
        if (comment.authorId != actorId && !canAdminProject(actorId, issue.projectId)) {
            throw ForbiddenException("Изменить комментарий может только его автор или администратор проекта.")
        }
        val clean = text.trim()
        if (clean.isEmpty()) return UiActionResult(false, error = "Пустой комментарий.")
        if (clean == comment.text) return UiActionResult(true, data = comment)
        val edited = comment.copy(text = clean)
        val updated = issue.copy(
            comments = issue.comments.mapTo(mutableListOf()) { if (it.id == commentId) edited else it },
            updatedAt = nowIso()
        )
        saveIssueUpdates(actorId, listOf(issue to updated), auditChange)
        return UiActionResult(true, data = edited)
    }

    @Synchronized
    fun deleteComment(actorId: String, issueId: String, commentId: String, auditChange: IntegrationChange? = null): UiActionResult<Unit> {
        val issue = getIssueById(issueId) ?: return UiActionResult(false, error = "Задача не найдена.")
        if (!canEditProject(actorId, issue.projectId)) throw ForbiddenException("Доступно только чтение задачи.")
        val cm = issue.comments.find { it.id == commentId } ?: throw NotFoundException("Комментарий не найден.")
        if (cm.authorId != actorId && !canAdminProject(actorId, issue.projectId)) {
            throw ForbiddenException("Удалить комментарий может только его автор или администратор проекта.")
        }
        val updated = issue.copy(
            comments = issue.comments.filterTo(mutableListOf()) { it.id != commentId },
            updatedAt = nowIso()
        )
        saveIssueUpdates(actorId, listOf(issue to updated), auditChange)
        return UiActionResult(true)
    }

    @Synchronized
    fun deleteUserAccount(actorId: String, workspaceId: String, targetUserId: String): UiActionResult<Unit> {
        if (!canAdminWorkspace(actorId, workspaceId)) {
            return UiActionResult(false, error = "Недостаточно прав для удаления учётной записи.")
        }
        if (actorId == targetUserId) {
            return UiActionResult(false, error = "Нельзя удалить собственную учётную запись.")
        }
        getUser(targetUserId) ?: return UiActionResult(false, error = "Учётная запись не найдена.")
        if (workspaces.any { it.ownerId == targetUserId }) {
            return UiActionResult(false, error = "Нельзя удалить владельца рабочего пространства.")
        }
        workspaces.forEach { ws -> ws.members.removeIf { it.userId == targetUserId } }
        projects.forEach { p -> p.members.removeIf { it.userId == targetUserId } }
        issues.forEach { i -> if (i.assigneeId == targetUserId) i.assigneeId = null }
        notifications.removeIf { it.recipientId == targetUserId }
        tokens.removeIf { it.subjectUserId == targetUserId }
        invitations.removeIf { it.invitedById == targetUserId }
        users.removeIf { it.id == targetUserId }
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun revokeToken(actorId: String, tokenId: String): UiActionResult<Unit> {
        val token = tokens.find { it.id == tokenId && canManageToken(actorId, it) }
            ?: return UiActionResult(false, error = "Токен не найден или недоступен.")
        if (!token.revoked) {
            token.revoked = true
            persist(IntegrationChange(actorId, token.channel, token.id, "revoke_token", "integration", token.id))
        }
        return UiActionResult(true)
    }

    private fun canManageToken(actorId: String, token: UiToken): Boolean =
        token.subjectUserId == actorId ||
            (token.workspaceIds.isNotEmpty() && token.workspaceIds.all { canAdminWorkspace(actorId, it) })

    @Synchronized
    fun deleteToken(actorId: String, tokenId: String): UiActionResult<Unit> {
        val token = tokens.find { it.id == tokenId && canManageToken(actorId, it) }
            ?: return UiActionResult(false, error = "Токен не найден или недоступен.")
        tokens.remove(token)
        persist(IntegrationChange(actorId, token.channel, token.id, "delete_token", "integration", token.id))
        return UiActionResult(true)
    }

    private fun UiIssueType.requiresField(fieldId: String): Boolean =
        fieldId in requiredOnCreate || transitions.any { fieldId in it.requiredFieldIds }

    @Synchronized
    fun toggleFieldArchive(actorId: String, projectId: String, fieldId: String): UiActionResult<Unit> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val field = project.customFields.find { it.id == fieldId } ?: return UiActionResult(false, error = "Поле не найдено.")
        if (!field.archived && project.issueTypes.any { it.requiresField(fieldId) }) {
            return UiActionResult(false, error = "Сначала уберите поле из обязательных полей рабочего процесса.")
        }
        field.archived = !field.archived
        syncDynamicBoardsForProject(projectId)
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun toggleFieldOptionArchive(
        actorId: String,
        projectId: String,
        fieldId: String,
        optionId: String,
        replacementId: String? = null
    ): UiActionResult<UiCustomField> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val fieldIndex = project.customFields.indexOfFirst { it.id == fieldId }
        if (fieldIndex < 0) return UiActionResult(false, error = "Поле не найдено.")
        val field = project.customFields[fieldIndex]
        if (field.type !in setOf("single_select", "multi_select")) {
            return UiActionResult(false, error = "Архивирование вариантов доступно только для списочных полей.")
        }
        val opt = field.options.find { it.id == optionId } ?: return UiActionResult(false, error = "Вариант списка не найден.")

        var updatedDefault = field.defaultValue
        if (!opt.archived) {
            val activeIds = field.options.filter { it.id != optionId && !it.archived }.map { it.id }.toSet()
            val isFieldRequired = field.required || project.issueTypes.any { it.requiresField(fieldId) }
            if (isFieldRequired && activeIds.isEmpty()) {
                return UiActionResult(false, error = "В обязательном списочном поле должен остаться хотя бы один активный вариант.")
            }
            if (replacementId != null && replacementId !in activeIds) {
                return UiActionResult(false, error = "Выберите активный вариант для замены.")
            }

            if (field.type == "single_select") {
                if (updatedDefault == optionId) {
                    if (replacementId == null) {
                        return UiActionResult(false, error = "Выберите замену для значения по умолчанию.")
                    }
                    updatedDefault = replacementId
                }
                if (replacementId != null) {
                    issues.filter { it.projectId == projectId && it.customFields[fieldId] == optionId }.forEach {
                        it.customFields[fieldId] = replacementId
                    }
                }
            } else {
                val defaultList = (updatedDefault as? List<*>)?.mapNotNull { it?.toString() }
                if (defaultList != null && optionId in defaultList) {
                    if (replacementId == null && isFieldRequired && defaultList.size == 1) {
                        return UiActionResult(false, error = "Выберите замену для значения по умолчанию.")
                    }
                    updatedDefault = defaultList.mapNotNull { id ->
                        when {
                            id != optionId -> id
                            replacementId != null -> replacementId
                            else -> null
                        }
                    }.distinct()
                }
                if (replacementId != null) {
                    issues.filter { it.projectId == projectId }.forEach { iss ->
                        val cur = (iss.customFields[fieldId] as? List<*>)?.mapNotNull { it?.toString() } ?: return@forEach
                        if (optionId in cur) {
                            iss.customFields[fieldId] = cur.map { if (it == optionId) replacementId else it }.distinct()
                        }
                    }
                }
            }
        }

        opt.archived = !opt.archived
        project.customFields[fieldIndex] = field.copy(defaultValue = updatedDefault)
        if (field.type == "single_select") {
            val activeOpts = project.customFields[fieldIndex].options.filter { !it.archived }
            boards.filter { it.projectId == projectId && it.groupBy == "custom_field" && it.groupFieldId == fieldId }.forEach { board ->
                val byId = activeOpts.associateBy { it.id }
                val existing = board.columns.filter { it.isEmptyColumn || it.value?.toString() in byId }
                    .map { col ->
                        val id = col.value?.toString()
                        if (!col.isEmptyColumn && id != null && id in byId) col.copy(title = byId.getValue(id).label) else col
                    }
                val present = existing.mapNotNull { it.value?.toString() }.toSet()
                val added = activeOpts.filter { it.id !in present }.map { UiBoardColumn(uid("col"), it.label, it.id) }
                board.columns.clear()
                board.columns.addAll(existing + added)
            }
        }
        persist()
        return UiActionResult(true, data = project.customFields[fieldIndex])
    }

    private fun syncDictionaryColumns(project: UiProject, grouping: String) {
        val names = when (grouping) {
            "status" -> project.statuses.associate { it.id to it.name }
            "priority" -> project.priorities.associate { it.id to it.name }
            else -> project.issueTypes.associate { it.id to it.name }
        }
        boards.filter { it.projectId == project.id && it.groupBy == grouping }.forEach { board ->
            val old = board.columns.mapNotNull { column ->
                names[column.value]?.let { column.copy(title = it) }
            }
            val assigned = old.mapTo(mutableSetOf()) { it.value }
            board.columns.clear()
            board.columns.addAll(old + names.filterKeys { it !in assigned }.map { (id, name) -> UiBoardColumn(uid("col"), name, id) })
        }
    }

    @Synchronized
    fun saveStatus(actorId: String, projectId: String, statusId: String?, name: String, color: String?, category: String?): UiActionResult<UiStatus> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val previous = statusId?.let { id -> project.statuses.find { it.id == id } ?: return UiActionResult(false, error = "Статус не найден.") }
        val clean = name.trim()
        val cleanColor = color ?: previous?.color ?: "#06b6d4"
        val cleanCategory = category ?: previous?.category ?: "in_progress"
        if (clean.isBlank() || clean.length > 120 || project.statuses.any { it.id != statusId && it.name.equals(clean, true) } ||
            cleanCategory !in setOf("todo", "in_progress", "done") || !Regex("#[0-9a-fA-F]{6}").matches(cleanColor)) {
            return UiActionResult(false, error = "Укажите уникальное название, допустимый цвет и категорию.")
        }
        val saved = UiStatus(statusId ?: uid("st"), clean, cleanColor, cleanCategory, previous?.order ?: project.statuses.size, previous?.archived ?: false)
        if (previous != null) project.statuses[project.statuses.indexOf(previous)] = saved else project.statuses += saved
        syncDictionaryColumns(project, "status")
        persist()
        return UiActionResult(true, data = saved)
    }

    @Synchronized
    fun savePriority(actorId: String, projectId: String, priorityId: String?, name: String): UiActionResult<UiPriority> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val previous = priorityId?.let { id -> project.priorities.find { it.id == id } ?: return UiActionResult(false, error = "Приоритет не найден.") }
        val clean = name.trim()
        if (clean.isBlank() || clean.length > 120 || project.priorities.any { it.id != priorityId && it.name.equals(clean, true) }) {
            return UiActionResult(false, error = "Укажите уникальное название приоритета.")
        }
        val saved = UiPriority(priorityId ?: uid("pr"), clean, previous?.order ?: project.priorities.size, previous?.archived ?: false)
        if (previous != null) project.priorities[project.priorities.indexOf(previous)] = saved else project.priorities += saved
        syncDictionaryColumns(project, "priority")
        persist()
        return UiActionResult(true, data = saved)
    }

    @Synchronized
    fun toggleStatusArchive(actorId: String, projectId: String, statusId: String, replacementId: String? = null): UiActionResult<Unit> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val status = project.statuses.find { it.id == statusId } ?: return UiActionResult(false, error = "Статус не найден.")
        if (!status.archived) {
            val active = project.statuses.filter { it.id != statusId && !it.archived }.map { it.id }.toSet()
            if (active.isEmpty()) return UiActionResult(false, error = "В проекте должен остаться активный статус.")
            if (replacementId != null && replacementId !in active) return UiActionResult(false, error = "Выберите активный статус для замены.")
            val initial = project.issueTypes.any { it.initialStatusId == statusId }
            val byType = project.issueTypes.associateBy { it.id }
            val stranded = issues.any { issue ->
                issue.projectId == projectId && !issue.archived &&
                    project.statuses.none { it.id == issue.statusId && it.category == "done" } &&
                    byType[issue.typeId]?.transitions.orEmpty().filter { it.fromStatusId == issue.statusId }.let { rules ->
                        rules.any { it.toStatusId == statusId } && rules.none { it.toStatusId in active }
                    }
            }
            if ((initial || stranded) && replacementId == null) {
                return UiActionResult(false, error = "Выберите замену для начального статуса или переходов.")
            }
            if (replacementId != null) {
                val updated = project.issueTypes.map { type ->
                    val transitions = type.transitions.map { rule ->
                        if (rule.toStatusId == statusId) rule.copy(toStatusId = replacementId) else rule
                    }.filter { it.fromStatusId != it.toStatusId }
                    val grouped = transitions.groupBy { it.fromStatusId to it.toStatusId }
                    if (grouped.values.any { rules -> rules.map { it.requiredFieldIds.toSet() }.distinct().size > 1 }) {
                        return UiActionResult(false, error = "Объединяемые переходы требуют разные поля. Выберите другую замену.")
                    }
                    val rules = grouped.values.map { it.first() }.toMutableList()
                    if (rules.none { it.fromStatusId == statusId && it.toStatusId in active }) {
                        rules += UiTransition(statusId, replacementId)
                    }
                    type.copy(initialStatusId = if (type.initialStatusId == statusId) replacementId else type.initialStatusId,
                        transitions = rules)
                }
                val nextTypes = updated.associateBy { it.id }
                val losesExit = issues.any { issue ->
                    if (issue.projectId != projectId || issue.archived || issue.statusId == statusId ||
                        project.statuses.any { it.id == issue.statusId && it.category == "done" }) false
                    else byType[issue.typeId]?.transitions.orEmpty().any { it.fromStatusId == issue.statusId } &&
                        nextTypes[issue.typeId]?.transitions.orEmpty().none { it.fromStatusId == issue.statusId && it.toStatusId in active }
                }
                if (losesExit) return UiActionResult(false, error = "Эта замена оставит задачи без доступного перехода.")
                project.issueTypes.clear()
                project.issueTypes.addAll(updated)
            }
        }
        status.archived = !status.archived
        syncDictionaryColumns(project, "status")
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun togglePriorityArchive(actorId: String, projectId: String, id: String, replacementId: String?): UiActionResult<Unit> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val priority = project.priorities.find { it.id == id } ?: return UiActionResult(false, error = "Приоритет не найден.")
        if (!priority.archived) {
            val active = project.priorities.filter { it.id != id && !it.archived }.map { it.id }.toSet()
            if (active.isEmpty()) return UiActionResult(false, error = "В проекте должен остаться активный приоритет.")
            if (project.defaultPriorityId == id) {
                if (replacementId !in active) return UiActionResult(false, error = "Выберите действующий приоритет по умолчанию.")
                project.defaultPriorityId = replacementId
            }
        }
        priority.archived = !priority.archived
        syncDictionaryColumns(project, "priority")
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun toggleTypeArchive(actorId: String, projectId: String, id: String, replacementId: String?): UiActionResult<Unit> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val type = project.issueTypes.find { it.id == id } ?: return UiActionResult(false, error = "Тип не найден.")
        if (!type.archived) {
            val active = project.issueTypes.filter { it.id != id && !it.archived }.map { it.id }.toSet()
            if (active.isEmpty()) return UiActionResult(false, error = "В проекте должен остаться активный тип.")
            if (project.defaultTypeId == id) {
                if (replacementId !in active) return UiActionResult(false, error = "Выберите действующий тип по умолчанию.")
                project.defaultTypeId = replacementId
            }
        }
        type.archived = !type.archived
        syncDictionaryColumns(project, "type")
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun deleteCustomField(actorId: String, projectId: String, fieldId: String): UiActionResult<Unit> {
        val proj = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) {
            return UiActionResult(false, error = "Недостаточно прав администратора проекта.")
        }
        if (proj.issueTypes.any { it.requiresField(fieldId) }) {
            return UiActionResult(false, error = "Сначала уберите поле из обязательных полей рабочего процесса.")
        }
        proj.customFields.removeIf { it.id == fieldId }
        issues.filter { it.projectId == projectId }.forEach { it.customFields.remove(fieldId) }
        boards.filter { it.projectId == projectId }.forEach { it.visibleFields.remove(fieldId) }
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun deleteStatus(actorId: String, projectId: String, statusId: String): UiActionResult<Unit> {
        val proj = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) {
            return UiActionResult(false, error = "Недостаточно прав администратора проекта.")
        }
        if (proj.statuses.size <= 1) {
            return UiActionResult(false, error = "В проекте должен остаться хотя бы один статус.")
        }
        if (issues.any { it.projectId == projectId && it.statusId == statusId }) {
            return UiActionResult(false, error = "Нельзя удалить статус, который используется в задачах.")
        }
        if (proj.issueTypes.any { it.initialStatusId == statusId }) {
            return UiActionResult(false, error = "Сначала измените начальный статус типа задачи.")
        }
        proj.statuses.removeIf { it.id == statusId }
        proj.issueTypes.forEach { t ->
            t.transitions.removeIf { it.fromStatusId == statusId || it.toStatusId == statusId }
        }
        boards.filter { it.projectId == projectId && it.groupBy == "status" }.forEach { b ->
            b.columns.removeIf { it.value == statusId }
        }
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun createIssueType(
        actorId: String,
        projectId: String,
        name: String,
        color: String?,
        initialStatusId: String? = null
    ): UiActionResult<UiIssueType> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val clean = name.trim()
        val cleanColor = color?.trim()?.takeIf { it.isNotBlank() } ?: "#f59e0b"
        if (clean.isBlank() || clean.length > 120 || project.issueTypes.any { it.name.equals(clean, true) }) {
            return UiActionResult(false, error = "Укажите уникальное название типа задачи.")
        }
        if (!Regex("#[0-9a-fA-F]{6}").matches(cleanColor)) {
            return UiActionResult(false, error = "Укажите корректный цвет в формате #RRGGBB.")
        }
        val activeStatuses = project.statuses.filterNot { it.archived }
        val resolvedInitial = initialStatusId?.takeIf { id -> activeStatuses.any { it.id == id } }
            ?: activeStatuses.firstOrNull()?.id
            ?: project.statuses.firstOrNull()?.id
            ?: return UiActionResult(false, error = "В проекте нет доступных статусов.")
        val created = UiIssueType(
            id = "type-${UUID.randomUUID().toString().take(6)}",
            name = clean,
            color = cleanColor,
            initialStatusId = resolvedInitial,
            allowedChildTypeIds = project.issueTypes.filter { it.id == "type-subtask" && !it.archived }.map { it.id },
            transitions = mutableListOf()
        )
        project.issueTypes += created
        syncDictionaryColumns(project, "type")
        persist()
        return UiActionResult(true, data = created)
    }

    @Synchronized
    fun updateIssueType(actorId: String, projectId: String, typeId: String, patch: UiIssueTypePatch): UiActionResult<UiIssueType> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val index = project.issueTypes.indexOfFirst { it.id == typeId }
        if (index < 0) return UiActionResult(false, error = "Тип задачи не найден.")
        val current = project.issueTypes[index]
        val nextName = patch.name?.trim() ?: current.name
        val nextColor = patch.color?.trim() ?: current.color
        if (patch.name != null && (nextName.isBlank() || nextName.length > 120 || project.issueTypes.any { it.id != typeId && it.name.equals(nextName, true) })) {
            return UiActionResult(false, error = "Укажите уникальное название типа задачи.")
        }
        if (patch.color != null && !Regex("#[0-9a-fA-F]{6}").matches(nextColor)) {
            return UiActionResult(false, error = "Укажите корректный цвет в формате #RRGGBB.")
        }
        val next = current.copy(
            name = nextName,
            color = nextColor,
            initialStatusId = patch.initialStatusId ?: current.initialStatusId,
            transitions = patch.transitions?.map { it.copy(requiredFieldIds = it.requiredFieldIds.distinct()) }?.toMutableList()
                ?: current.transitions,
            requiredOnCreate = patch.requiredOnCreate?.distinct() ?: current.requiredOnCreate,
            allowedChildTypeIds = patch.allowedChildTypeIds?.distinct() ?: current.allowedChildTypeIds
        )
        val activeStatuses = project.statuses.filterNot { it.archived }.map { it.id }.toSet()
        if (patch.initialStatusId != null && next.initialStatusId !in activeStatuses) {
            return UiActionResult(false, error = "Выберите действующий начальный статус.")
        }
        if (patch.transitions != null) {
            val statusIds = project.statuses.map { it.id }.toSet()
            val keys = next.transitions.map { it.fromStatusId to it.toStatusId }
            if (keys.distinct().size != keys.size || keys.any { (from, to) ->
                from == to || from !in statusIds || to !in activeStatuses
            }) return UiActionResult(false, error = "Проверьте статусы и исключите повторяющиеся переходы.")
            val currentOutgoing = current.transitions.filter { it.toStatusId in activeStatuses }.map { it.fromStatusId }.toSet()
            val nextOutgoing = next.transitions.map { it.fromStatusId }.toSet()
            val stranded = issues.firstOrNull {
                it.projectId == projectId && it.typeId == typeId && !it.archived &&
                    it.statusId in currentOutgoing && it.statusId !in nextOutgoing &&
                    project.statuses.none { status -> status.id == it.statusId && status.category == "done" }
            }
            if (stranded != null) {
                return UiActionResult(false, error = "Добавьте переход для статуса задачи ${stranded.key} или сначала переведите её в другой статус.")
            }
        }
        val allowedRequirements = setOf("title", "description", "assigneeId", "dueDate") +
            project.customFields.filter { !it.archived && it.type != "computed" && it.appliesTo(typeId) }.map { it.id }
        val updatedRequirements = patch.requiredOnCreate.orEmpty() + patch.transitions.orEmpty().flatMap { it.requiredFieldIds }
        if (updatedRequirements.any { it !in allowedRequirements }) {
            return UiActionResult(false, error = "Для этого типа задачи доступно не каждое выбранное обязательное поле.")
        }
        if (patch.allowedChildTypeIds != null) {
            if (next.allowedChildTypeIds.any { id -> project.issueTypes.none { it.id == id } }) {
                return UiActionResult(false, error = "Неизвестный тип подзадачи.")
            }
            val parentIds = issues.filter { it.projectId == projectId && it.typeId == typeId }.map { it.id }.toSet()
            val invalid = issues.firstOrNull { it.parentId in parentIds && it.typeId !in next.allowedChildTypeIds }
            if (invalid != null) return UiActionResult(false, error = "Сначала измените тип или родителя подзадачи ${invalid.key}.")
        }
        project.issueTypes[index] = next
        syncDictionaryColumns(project, "type")
        syncDynamicBoardsForProject(projectId)
        persist()
        return UiActionResult(true, data = next)
    }

    @Synchronized
    fun deletePriority(actorId: String, projectId: String, priorityId: String): UiActionResult<Unit> {
        val proj = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) {
            return UiActionResult(false, error = "Недостаточно прав администратора проекта.")
        }
        if (proj.priorities.size <= 1) {
            return UiActionResult(false, error = "В проекте должен остаться хотя бы один приоритет.")
        }
        if (issues.any { it.projectId == projectId && it.priorityId == priorityId }) {
            return UiActionResult(false, error = "Нельзя удалить приоритет, который используется в задачах.")
        }
        proj.priorities.removeIf { it.id == priorityId }
        proj.priorities.forEachIndexed { idx, p -> p.order = idx }
        if (proj.defaultPriorityId == priorityId) proj.defaultPriorityId = null
        boards.filter { it.projectId == projectId && it.groupBy == "priority" }.forEach { b ->
            b.columns.removeIf { it.value == priorityId }
        }
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun saveLinkType(
        actorId: String,
        projectId: String,
        linkTypeId: String?,
        name: String,
        forwardLabel: String,
        inverseLabel: String?,
        symmetric: Boolean
    ): UiActionResult<UiLinkType> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val previous = linkTypeId?.let { id ->
            project.linkTypes.find { it.id == id } ?: return UiActionResult(false, error = "Тип связи не найден.")
        }
        val cleanName = name.trim()
        val cleanForward = forwardLabel.trim()
        val cleanInverse = if (symmetric) cleanForward else inverseLabel?.trim().orEmpty()
        if (cleanName.isBlank() || cleanName.length > 120 || project.linkTypes.any { it.id != linkTypeId && it.name.equals(cleanName, true) }) {
            return UiActionResult(false, error = "Укажите уникальное название типа связи.")
        }
        if (cleanForward.isBlank() || cleanForward.length > 120) {
            return UiActionResult(false, error = "Укажите прямую подпись связи.")
        }
        if (!symmetric && (cleanInverse.isBlank() || cleanInverse.length > 120)) {
            return UiActionResult(false, error = "Укажите обратную подпись для асимметричной связи.")
        }
        val saved = UiLinkType(
            id = linkTypeId ?: uid("lt"),
            name = cleanName,
            forwardLabel = cleanForward,
            inverseLabel = cleanInverse,
            symmetric = symmetric,
            archived = previous?.archived ?: false
        )
        if (previous != null) project.linkTypes[project.linkTypes.indexOf(previous)] = saved else project.linkTypes += saved
        persist()
        return UiActionResult(true, data = saved)
    }

    @Synchronized
    fun toggleLinkTypeArchive(actorId: String, projectId: String, linkTypeId: String): UiActionResult<Unit> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        val lt = project.linkTypes.find { it.id == linkTypeId } ?: return UiActionResult(false, error = "Тип связи не найден.")
        lt.archived = !lt.archived
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun deleteLinkType(actorId: String, projectId: String, linkTypeId: String): UiActionResult<Unit> {
        val project = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) return UiActionResult(false, error = "Требуются права администратора проекта.")
        if (project.linkTypes.none { it.id == linkTypeId }) return UiActionResult(false, error = "Тип связи не найден.")
        if (links.any { it.linkTypeId == linkTypeId }) {
            return UiActionResult(false, error = "Нельзя удалить тип связи, который используется в задачах. Переведите его в архив.")
        }
        project.linkTypes.removeIf { it.id == linkTypeId }
        persist()
        return UiActionResult(true)
    }

    @Synchronized
    fun deleteIssueType(actorId: String, projectId: String, typeId: String): UiActionResult<Unit> {
        val proj = getProject(projectId) ?: return UiActionResult(false, error = "Проект не найден.")
        if (!canAdminProject(actorId, projectId)) {
            return UiActionResult(false, error = "Недостаточно прав администратора проекта.")
        }
        if (proj.issueTypes.size <= 1) {
            return UiActionResult(false, error = "В проекте должен остаться хотя бы один тип задач.")
        }
        if (issues.any { it.projectId == projectId && it.typeId == typeId }) {
            return UiActionResult(false, error = "Нельзя удалить тип, который используется в задачах.")
        }
        proj.issueTypes.removeIf { it.id == typeId }
        proj.issueTypes.replaceAll { it.copy(allowedChildTypeIds = it.allowedChildTypeIds - typeId) }
        proj.customFields.replaceAll { field ->
            if (typeId !in field.applicableTypeIds) field
            else field.copy(applicableTypeIds = field.applicableTypeIds - typeId, archived = field.archived || field.applicableTypeIds.size == 1)
        }
        if (proj.defaultTypeId == typeId) proj.defaultTypeId = null
        persist()
        return UiActionResult(true)
    }
}
