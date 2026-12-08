package ru.ravel.ultracker.web

import com.fasterxml.jackson.annotation.JsonIgnore
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import ru.ravel.ultracker.access.domain.*
import ru.ravel.ultracker.access.repository.*
import ru.ravel.ultracker.access.service.IntegrationAudit
import ru.ravel.ultracker.access.service.IntegrationChange
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

data class WorkspaceTemplatesPayload(
    val templates: List<UiProjectTemplate> = emptyList()
)

data class ProjectConfigPayload(
    val statuses: List<UiStatus> = emptyList(),
    val priorities: List<UiPriority> = emptyList(),
    val issueTypes: List<UiIssueType> = emptyList(),
    @get:JsonIgnore
    val customFields: List<UiCustomField> = emptyList(),
    val linkTypes: List<UiLinkType> = emptyList(),
    val defaultTypeId: String? = null,
    val defaultPriorityId: String? = null,
    val slug: String? = null,
    val sortOrder: Int? = null
)

data class IssuePayload(
    val tags: List<String> = emptyList(),
    val checklists: List<UiChecklist> = emptyList(),
    val comments: List<UiComment> = emptyList(),
    val history: List<UiHistoryEntry> = emptyList(),
    val cardColor: String? = null
)

data class BoardPayload(
    val columns: List<UiBoardColumn> = emptyList(),
    val visibleFields: List<String> = emptyList(),
    val manualOrder: Map<String, List<String>> = emptyMap(),
    val filterMatchMode: String = "all",
    val filterConditions: List<UiBoardCondition> = emptyList(),
    val groupRegexSource: String? = null,
    val groupRegexPattern: String? = null,
    val groupRegexIndex: Int = 1,
    val sortOrder: Int? = null
)

data class CanvasPayload(
    val nodes: List<UiCanvasNode> = emptyList(),
    val edges: List<UiCanvasEdge> = emptyList(),
    val sortOrder: Int? = null
)

data class TokenPayload(
    val workspaceIds: List<String> = emptyList(),
    val operations: List<String> = emptyList(),
    val projectIds: List<String>? = null
)

data class LoadedUiSnapshot(
    val users: List<UiUser>,
    val workspaces: List<UiWorkspace>,
    val projects: List<UiProject>,
    val issues: List<UiIssue>,
    val links: List<UiIssueLink>,
    val boards: List<UiBoard>,
    val canvases: List<UiCanvas>,
    val notifications: List<UiNotification>,
    val tokens: List<UiToken>,
    val invitations: List<UiInvitation> = emptyList()
)

@Service
class UiPersistenceService(
    private val objectMapper: ObjectMapper,
    private val jdbc: JdbcTemplate,
    private val audit: IntegrationAudit,
    private val fieldStorage: CustomFieldStorage,
    private val creationRetries: IssueCreationRetries,
    private val userRepository: UserRepository,
    private val workspaceRepository: WorkspaceRepository,
    private val workspaceMemberRepository: WorkspaceMemberRepository,
    private val workspaceInvitationRepository: WorkspaceInvitationRepository,
    private val projectRepository: ProjectRepository,
    private val projectMemberRepository: ProjectMemberRepository,
    private val issueRepository: IssueEntityRepository,
    private val issueLinkRepository: IssueLinkEntityRepository,
    private val boardRepository: BoardEntityRepository,
    private val canvasRepository: CanvasEntityRepository,
    private val notificationRepository: NotificationEntityRepository,
    private val apiTokenRepository: ApiTokenEntityRepository
) {

    @Transactional(readOnly = true)
    fun loadAll(
        defaultTemplatesProvider: () -> MutableList<UiProjectTemplate>,
        defaultProjectConfigProvider: () -> ProjectConfigPayload
    ): LoadedUiSnapshot {
        val users = userRepository.findAll().map { u ->
            UiUser(
                id = u.id.toString(),
                name = u.displayName,
                handle = u.handle,
                email = u.email,
                initials = u.initials.ifBlank { computeInitials(u.displayName) },
                title = u.title,
                passwordHash = u.passwordHash,
                enabled = u.enabled
            )
        }

        val wsMembersByWs = workspaceMemberRepository.findAll().groupBy { it.workspaceId }
        val workspaces = workspaceRepository.findAll().map { ws ->
            val templatesPayload = parseJson(ws.templatesJson, WorkspaceTemplatesPayload::class.java)
            val templates = templatesPayload?.templates?.takeIf { it.isNotEmpty() }?.toMutableList()
                ?: defaultTemplatesProvider()
            val members = wsMembersByWs[ws.id].orEmpty().map { m ->
                UiWorkspaceMember(m.userId.toString(), m.role.name.lowercase())
            }.toMutableList()
            UiWorkspace(
                id = ws.id.toString(),
                name = ws.name,
                slug = ws.slug,
                ownerId = ws.ownerId.toString(),
                members = members,
                templates = templates
            )
        }

        val projMembersByProj = projectMemberRepository.findAll().groupBy { it.projectId }
        val workspaceSlugs = workspaces.associate { it.id to it.slug }
        val projectConfigs = projectRepository.findAll().sortedBy { it.createdAt }.map { p ->
            p to (parseJson(p.configJson, ProjectConfigPayload::class.java)
                ?.takeIf { it.statuses.isNotEmpty() }
                ?: defaultProjectConfigProvider())
        }
        val storedDefinitions = fieldStorage.definitions()
        val usedSlugs = projectConfigs.mapNotNull { (_, cfg) -> cfg.slug }.toMutableSet()
        val projects = projectConfigs.mapIndexed { idx, (p, cfg) ->
            val members = projMembersByProj[p.id].orEmpty().map { m ->
                UiProjectMember(m.userId.toString(), m.role.name.lowercase())
            }.toMutableList()
            UiProject(
                id = p.id.toString(),
                workspaceId = p.workspaceId.toString(),
                key = p.projectKey,
                name = p.name,
                description = p.description,
                isPrivate = p.isPrivate,
                members = members,
                statuses = cfg.statuses.toMutableList(),
                priorities = cfg.priorities.toMutableList(),
                issueTypes = cfg.issueTypes.map { it.copy(transitions = it.transitions.toMutableList()) }.toMutableList(),
                customFields = (storedDefinitions[p.id] ?: cfg.customFields).map { it.copy(options = it.options.toMutableList()) }.toMutableList(),
                linkTypes = cfg.linkTypes.toMutableList(),
                nextIssueNumber = p.nextIssueNumber,
                defaultTypeId = cfg.defaultTypeId,
                defaultPriorityId = cfg.defaultPriorityId,
                slug = cfg.slug ?: availableProjectSlug(
                    projectSlug(workspaceSlugs.getValue(p.workspaceId.toString()), p.projectKey), usedSlugs
                ).also { usedSlugs += it },
                sortOrder = cfg.sortOrder ?: idx
            )
        }.sortedBy { it.sortOrder }

        val storedValues = fieldStorage.values()
        val issues = issueRepository.findAll().map { e ->
            val payload = parseJson(e.payloadJson, IssuePayload::class.java) ?: IssuePayload()
            UiIssue(
                id = e.id,
                key = e.issueKey,
                projectId = e.projectId.toString(),
                workspaceId = e.workspaceId.toString(),
                title = e.title,
                description = e.description,
                typeId = e.typeId,
                statusId = e.statusId,
                priorityId = e.priorityId,
                requesterId = e.requesterId,
                authorId = e.authorId,
                assigneeId = e.assigneeId,
                dueDate = e.dueDate,
                tags = payload.tags.toMutableList(),
                customFields = storedValues[e.id].orEmpty().toMutableMap(),
                parentId = e.parentId,
                checklists = payload.checklists.map { cl -> cl.copy(items = cl.items.toMutableList()) }.toMutableList(),
                comments = payload.comments.toMutableList(),
                history = payload.history.toMutableList(),
                archived = e.archived,
                cardColor = payload.cardColor,
                createdAt = e.createdAt,
                updatedAt = e.updatedAt
            )
        }

        val links = issueLinkRepository.findAll().map { e ->
            UiIssueLink(
                id = e.id,
                linkTypeId = e.linkTypeId,
                sourceIssueId = e.sourceIssueId,
                targetIssueId = e.targetIssueId,
                createdById = e.createdById,
                createdAt = e.createdAt
            )
        }

        val boards = boardRepository.findAll().mapIndexed { idx, e ->
            val payload = parseJson(e.payloadJson, BoardPayload::class.java) ?: BoardPayload()
            UiBoard(
                id = e.id,
                projectId = e.projectId.toString(),
                name = e.name,
                groupBy = e.groupBy,
                groupFieldId = e.groupFieldId,
                columns = payload.columns.toMutableList(),
                sortBy = e.sortBy,
                visibleFields = payload.visibleFields.toMutableList(),
                manualOrder = payload.manualOrder.mapValues { it.value.toMutableList() }.toMutableMap(),
                filterMatchMode = payload.filterMatchMode,
                filterConditions = payload.filterConditions.toMutableList(),
                groupRegexSource = payload.groupRegexSource,
                groupRegexPattern = payload.groupRegexPattern,
                groupRegexIndex = payload.groupRegexIndex,
                sortOrder = payload.sortOrder ?: idx
            )
        }.sortedBy { it.sortOrder }

        val canvases = canvasRepository.findAll().mapIndexed { idx, e ->
            val payload = parseJson(e.payloadJson, CanvasPayload::class.java) ?: CanvasPayload()
            UiCanvas(
                id = e.id,
                projectId = e.projectId.toString(),
                name = e.name,
                nodes = payload.nodes.toMutableList(),
                edges = payload.edges.toMutableList(),
                sortOrder = payload.sortOrder ?: idx
            )
        }.sortedBy { it.sortOrder }

        val notifications = notificationRepository.findAll().map { e ->
            UiNotification(
                id = e.id,
                recipientId = e.recipientId.toString(),
                type = e.type,
                issueId = e.issueId,
                actorId = e.actorId,
                preview = e.preview,
                read = e.isRead,
                createdAt = e.createdAt
            )
        }

        val tokens = apiTokenRepository.findAll().map { e ->
            val payload = parseJson(e.payloadJson, TokenPayload::class.java) ?: TokenPayload()
            UiToken(
                id = e.id,
                name = e.name,
                channel = e.channel,
                profile = e.profile,
                subjectUserId = e.subjectUserId.toString(),
                workspaceIds = payload.workspaceIds,
                operations = payload.operations,
                audience = e.audience,
                createdAt = e.createdAt,
                expiresAt = e.expiresAt,
                revoked = e.revoked,
                tokenValue = e.tokenValue,
                projectIds = payload.projectIds
            )
        }

        val invitations = workspaceInvitationRepository.findAll().sortedByDescending { it.createdAt }.map { inv ->
            UiInvitation(
                id = inv.id.toString(),
                workspaceId = inv.workspaceId.toString(),
                email = inv.email,
                role = inv.role.name.lowercase(),
                token = inv.token,
                status = inv.status.name.lowercase(),
                invitedById = inv.invitedById.toString(),
                expiresAt = inv.expiresAt.toString(),
                createdAt = inv.createdAt.toString()
            )
        }

        return LoadedUiSnapshot(
            users = users,
            workspaces = workspaces,
            projects = projects,
            issues = issues,
            links = links,
            boards = boards,
            canvases = canvases,
            notifications = notifications,
            tokens = tokens,
            invitations = invitations
        )
    }

    @Transactional
    fun saveAll(
        users: List<UiUser>,
        workspaces: List<UiWorkspace>,
        projects: List<UiProject>,
        issues: List<UiIssue>,
        links: List<UiIssueLink>,
        boards: List<UiBoard>,
        canvases: List<UiCanvas>,
        notifications: List<UiNotification>,
        tokens: List<UiToken>,
        invitations: List<UiInvitation> = emptyList(),
        auditChange: IntegrationChange? = null,
        receipt: IssueCreateReceipt? = null
    ) {
        receipt?.let(creationRetries::record)
        // 0. Delete stale rows in strict reverse FK order before upserts
        val userUuids = users.map { UUID.fromString(it.id) }.toSet()
        val wsUuids = workspaces.map { UUID.fromString(it.id) }.toSet()
        val projUuids = projects.map { UUID.fromString(it.id) }.toSet()
        val issueIds = issues.map { it.id }.toSet()
        val linkIds = links.map { it.id }.toSet()
        val boardIds = boards.map { it.id }.toSet()
        val canvasIds = canvases.map { it.id }.toSet()
        val notifIds = notifications.map { it.id }.toSet()
        val tokenIds = tokens.map { it.id }.toSet()
        val invitationUuids = invitations.map { UUID.fromString(it.id) }.toSet()

        val staleTokens0 = apiTokenRepository.findAll().filter { it.id !in tokenIds }
        if (staleTokens0.isNotEmpty()) { apiTokenRepository.deleteAll(staleTokens0); apiTokenRepository.flush() }

        val staleNotifs0 = notificationRepository.findAll().filter { it.id !in notifIds }
        if (staleNotifs0.isNotEmpty()) { notificationRepository.deleteAll(staleNotifs0); notificationRepository.flush() }

        val staleCanvases0 = canvasRepository.findAll().filter { it.id !in canvasIds }
        if (staleCanvases0.isNotEmpty()) { canvasRepository.deleteAll(staleCanvases0); canvasRepository.flush() }

        val staleBoards0 = boardRepository.findAll().filter { it.id !in boardIds }
        if (staleBoards0.isNotEmpty()) { boardRepository.deleteAll(staleBoards0); boardRepository.flush() }

        val staleLinks0 = issueLinkRepository.findAll().filter { it.id !in linkIds }
        if (staleLinks0.isNotEmpty()) { issueLinkRepository.deleteAll(staleLinks0); issueLinkRepository.flush() }

        val staleIssues0 = issueRepository.findAll().filter { it.id !in issueIds }
        if (staleIssues0.isNotEmpty()) { issueRepository.deleteAll(staleIssues0); issueRepository.flush() }

        val staleProjMembers0 = projectMemberRepository.findAll().filter { it.projectId !in projUuids || it.userId !in userUuids }
        if (staleProjMembers0.isNotEmpty()) { projectMemberRepository.deleteAll(staleProjMembers0); projectMemberRepository.flush() }

        val staleProjects0 = projectRepository.findAll().filter { it.id !in projUuids }
        if (staleProjects0.isNotEmpty()) { projectRepository.deleteAll(staleProjects0); projectRepository.flush() }

        val staleInvitations0 = workspaceInvitationRepository.findAll().filter {
            it.id !in invitationUuids || it.workspaceId !in wsUuids || it.invitedById !in userUuids
        }
        if (staleInvitations0.isNotEmpty()) { workspaceInvitationRepository.deleteAll(staleInvitations0); workspaceInvitationRepository.flush() }

        val staleWsMembers0 = workspaceMemberRepository.findAll().filter { it.workspaceId !in wsUuids || it.userId !in userUuids }
        if (staleWsMembers0.isNotEmpty()) { workspaceMemberRepository.deleteAll(staleWsMembers0); workspaceMemberRepository.flush() }

        val staleWorkspaces0 = workspaceRepository.findAll().filter { it.id !in wsUuids }
        if (staleWorkspaces0.isNotEmpty()) { workspaceRepository.deleteAll(staleWorkspaces0); workspaceRepository.flush() }

        val staleUsers0 = userRepository.findAll().filter { it.id !in userUuids }
        if (staleUsers0.isNotEmpty()) { userRepository.deleteAll(staleUsers0); userRepository.flush() }

        // 1. Users
        val existingUsers = userRepository.findAll().associateBy { it.id }
        for (u in users) {
            val uuid = UUID.fromString(u.id)
            val entity = existingUsers[uuid]
            if (entity != null) {
                entity.displayName = u.name
                entity.handle = u.handle
                entity.email = u.email
                entity.initials = u.initials
                entity.title = u.title
                entity.passwordHash = u.passwordHash
                entity.enabled = u.enabled
                userRepository.save(entity)
            } else {
                userRepository.save(
                    UserEntity(
                        id = uuid,
                        oidcSub = "local:$uuid",
                        email = u.email,
                        handle = u.handle,
                        displayName = u.name,
                        title = u.title,
                        passwordHash = u.passwordHash,
                        initials = u.initials,
                        enabled = u.enabled
                    )
                )
            }
        }
        userRepository.flush()

        // 2. Workspaces & Workspace Members
        val existingWorkspaces = workspaceRepository.findAll().associateBy { it.id }
        for (ws in workspaces) {
            val wsUuid = UUID.fromString(ws.id)
            val templatesJson = objectMapper.writeValueAsString(WorkspaceTemplatesPayload(ws.templates))
            val entity = existingWorkspaces[wsUuid]
            if (entity != null) {
                entity.name = ws.name
                entity.slug = ws.slug
                entity.ownerId = UUID.fromString(ws.ownerId)
                entity.templatesJson = templatesJson
                workspaceRepository.save(entity)
            } else {
                workspaceRepository.save(
                    WorkspaceEntity(
                        id = wsUuid,
                        name = ws.name,
                        slug = ws.slug,
                        ownerId = UUID.fromString(ws.ownerId),
                        templatesJson = templatesJson
                    )
                )
            }
        }
        workspaceRepository.flush()

        val allExistingWsMembers = workspaceMemberRepository.findAll().groupBy { it.workspaceId }
        for (ws in workspaces) {
            val wsUuid = UUID.fromString(ws.id)
            val currentMap = ws.members.associate { UUID.fromString(it.userId) to toWorkspaceRole(it.role) }
            val existingList = allExistingWsMembers[wsUuid].orEmpty()
            val toDelete = existingList.filter { it.userId !in currentMap.keys }
            if (toDelete.isNotEmpty()) {
                workspaceMemberRepository.deleteAll(toDelete)
                workspaceMemberRepository.flush()
            }
            val existingByUser = existingList.associateBy { it.userId }
            for ((uUuid, role) in currentMap) {
                val ex = existingByUser[uUuid]
                if (ex != null) {
                    if (ex.role != role) {
                        ex.role = role
                        workspaceMemberRepository.save(ex)
                    }
                } else {
                    workspaceMemberRepository.save(
                        WorkspaceMemberEntity(workspaceId = wsUuid, userId = uUuid, role = role)
                    )
                }
            }
        }
        workspaceMemberRepository.flush()

        // 3. Projects & Project Members
        val existingProjects = projectRepository.findAll().associateBy { it.id }
        for (p in projects) {
            val pUuid = UUID.fromString(p.id)
            val cfgJson = objectMapper.writeValueAsString(
                ProjectConfigPayload(
                    statuses = p.statuses,
                    priorities = p.priorities,
                    issueTypes = p.issueTypes,
                    linkTypes = p.linkTypes,
                    defaultTypeId = p.defaultTypeId,
                    defaultPriorityId = p.defaultPriorityId,
                    slug = p.slug,
                    sortOrder = p.sortOrder
                )
            )
            val entity = existingProjects[pUuid]
            if (entity != null) {
                entity.name = p.name
                entity.description = p.description
                entity.isPrivate = p.isPrivate
                entity.nextIssueNumber = p.nextIssueNumber
                entity.configJson = cfgJson
                projectRepository.save(entity)
            } else {
                projectRepository.save(
                    ProjectEntity(
                        id = pUuid,
                        workspaceId = UUID.fromString(p.workspaceId),
                        projectKey = p.key,
                        name = p.name,
                        description = p.description,
                        isPrivate = p.isPrivate,
                        nextIssueNumber = p.nextIssueNumber,
                        configJson = cfgJson
                    )
                )
            }
        }
        projectRepository.flush()
        fieldStorage.saveDefinitions(projects)

        val allExistingProjMembers = projectMemberRepository.findAll().groupBy { it.projectId }
        for (p in projects) {
            val pUuid = UUID.fromString(p.id)
            val currentMap = p.members.associate { UUID.fromString(it.userId) to toProjectRole(it.role) }
            val existingList = allExistingProjMembers[pUuid].orEmpty()
            val toDelete = existingList.filter { it.userId !in currentMap.keys }
            if (toDelete.isNotEmpty()) {
                projectMemberRepository.deleteAll(toDelete)
                projectMemberRepository.flush()
            }
            val existingByUser = existingList.associateBy { it.userId }
            for ((uUuid, role) in currentMap) {
                val ex = existingByUser[uUuid]
                if (ex != null) {
                    if (ex.role != role) {
                        ex.role = role
                        projectMemberRepository.save(ex)
                    }
                } else {
                    projectMemberRepository.save(
                        ProjectMemberEntity(projectId = pUuid, userId = uUuid, role = role)
                    )
                }
            }
        }
        projectMemberRepository.flush()

        // 4. Issues
        for (i in issues) {
            val payloadJson = objectMapper.writeValueAsString(
                IssuePayload(
                    tags = i.tags,
                    checklists = i.checklists,
                    comments = i.comments,
                    history = i.history,
                    cardColor = i.cardColor
                )
            )
            issueRepository.save(
                IssueEntity(
                    id = i.id,
                    issueKey = i.key,
                    projectId = UUID.fromString(i.projectId),
                    workspaceId = UUID.fromString(i.workspaceId),
                    title = i.title,
                    description = i.description,
                    typeId = i.typeId,
                    statusId = i.statusId,
                    priorityId = i.priorityId,
                    requesterId = i.requesterId,
                    authorId = i.authorId,
                    assigneeId = i.assigneeId,
                    dueDate = i.dueDate,
                    parentId = i.parentId,
                    archived = i.archived,
                    payloadJson = payloadJson,
                    searchTags = i.tags.joinToString(" "),
                    createdAt = i.createdAt,
                    updatedAt = i.updatedAt
                )
            )
        }
        issueRepository.flush()
        fieldStorage.saveValues(issues, projects)
        val previousTags = jdbc.query("SELECT issue_id, tag FROM issue_tags") { row, _ ->
            row.getString("issue_id") to row.getString("tag")
        }.groupBy({ it.first }, { it.second })
        for (issue in issues) {
            val tags = issue.tags.map { it.trim().removePrefix("#").trim().lowercase() }.filter(String::isNotEmpty).toSet()
            if (previousTags[issue.id].orEmpty().toSet() != tags) {
                jdbc.update("DELETE FROM issue_tags WHERE issue_id = ?", issue.id)
                tags.forEach { tag -> jdbc.update("INSERT INTO issue_tags (issue_id, tag) VALUES (?, ?)", issue.id, tag) }
            }
        }

        // 5. Issue Links
        for (l in links) {
            issueLinkRepository.save(
                IssueLinkEntity(
                    id = l.id,
                    linkTypeId = l.linkTypeId,
                    sourceIssueId = l.sourceIssueId,
                    targetIssueId = l.targetIssueId,
                    createdById = l.createdById,
                    createdAt = l.createdAt
                )
            )
        }

        // 6. Boards
        for (b in boards) {
            val payloadJson = objectMapper.writeValueAsString(
                BoardPayload(
                    columns = b.columns,
                    visibleFields = b.visibleFields,
                    manualOrder = b.manualOrder,
                    filterMatchMode = b.filterMatchMode,
                    filterConditions = b.filterConditions,
                    groupRegexSource = b.groupRegexSource,
                    groupRegexPattern = b.groupRegexPattern,
                    groupRegexIndex = b.groupRegexIndex,
                    sortOrder = b.sortOrder
                )
            )
            boardRepository.save(
                BoardEntity(
                    id = b.id,
                    projectId = UUID.fromString(b.projectId),
                    name = b.name,
                    groupBy = b.groupBy,
                    groupFieldId = b.groupFieldId,
                    sortBy = b.sortBy,
                    payloadJson = payloadJson
                )
            )
        }

        // 7. Canvases
        for (c in canvases) {
            val payloadJson = objectMapper.writeValueAsString(
                CanvasPayload(nodes = c.nodes, edges = c.edges, sortOrder = c.sortOrder)
            )
            canvasRepository.save(
                CanvasEntity(
                    id = c.id,
                    projectId = UUID.fromString(c.projectId),
                    name = c.name,
                    payloadJson = payloadJson
                )
            )
        }

        // 8. Notifications
        for (n in notifications) {
            notificationRepository.save(
                NotificationEntity(
                    id = n.id,
                    recipientId = UUID.fromString(n.recipientId),
                    type = n.type,
                    issueId = n.issueId,
                    actorId = n.actorId,
                    preview = n.preview,
                    isRead = n.read,
                    createdAt = n.createdAt
                )
            )
        }

        // 9. API Tokens
        for (t in tokens) {
            val payloadJson = objectMapper.writeValueAsString(
                TokenPayload(workspaceIds = t.workspaceIds, operations = t.operations, projectIds = t.projectIds)
            )
            apiTokenRepository.save(
                ApiTokenEntity(
                    id = t.id,
                    name = t.name,
                    channel = t.channel,
                    profile = t.profile,
                    subjectUserId = UUID.fromString(t.subjectUserId),
                    audience = t.audience,
                    revoked = t.revoked,
                    tokenValue = t.tokenValue,
                    payloadJson = payloadJson,
                    createdAt = t.createdAt,
                    expiresAt = t.expiresAt
                )
            )
        }

        // 10. Workspace Invitations
        val existingInvitations = workspaceInvitationRepository.findAll().associateBy { it.id }
        for (inv in invitations) {
            val invUuid = UUID.fromString(inv.id)
            val entity = existingInvitations[invUuid]
            val invStatus = toInvitationStatus(inv.status)
            if (entity != null) {
                if (entity.status != invStatus) {
                    entity.status = invStatus
                    workspaceInvitationRepository.save(entity)
                }
            } else {
                workspaceInvitationRepository.save(
                    WorkspaceInvitationEntity(
                        id = invUuid,
                        workspaceId = UUID.fromString(inv.workspaceId),
                        email = inv.email,
                        role = toWorkspaceRole(inv.role),
                        token = inv.token,
                        status = invStatus,
                        invitedById = UUID.fromString(inv.invitedById),
                        expiresAt = Instant.parse(inv.expiresAt),
                        createdAt = Instant.parse(inv.createdAt)
                    )
                )
            }
        }
        workspaceInvitationRepository.flush()
        auditChange?.let(audit::record)
    }

    @Transactional
    fun clearAllInDb() {
        audit.clear()
        creationRetries.clear()
        apiTokenRepository.deleteAll()
        notificationRepository.deleteAll()
        canvasRepository.deleteAll()
        boardRepository.deleteAll()
        issueLinkRepository.deleteAll()
        issueRepository.deleteAll()
        projectMemberRepository.deleteAll()
        projectRepository.deleteAll()
        workspaceInvitationRepository.deleteAll()
        workspaceMemberRepository.deleteAll()
        workspaceRepository.deleteAll()
        userRepository.deleteAll()
    }

    private fun <T> parseJson(raw: String?, clazz: Class<T>): T? {
        if (raw.isNullOrBlank() || raw == "{}" || raw == "[]") return null
        return try {
            objectMapper.readValue(raw, clazz)
        } catch (_: Exception) {
            null
        }
    }

    private fun toWorkspaceRole(role: String): WorkspaceRole = when (role.lowercase()) {
        "workspace_owner" -> WorkspaceRole.WORKSPACE_OWNER
        "workspace_admin" -> WorkspaceRole.WORKSPACE_ADMIN
        "viewer" -> WorkspaceRole.VIEWER
        else -> WorkspaceRole.MEMBER
    }

    private fun toProjectRole(role: String): ProjectRole = when (role.lowercase()) {
        "project_admin" -> ProjectRole.PROJECT_ADMIN
        "viewer" -> ProjectRole.VIEWER
        else -> ProjectRole.MEMBER
    }

    private fun toInvitationStatus(status: String): InvitationStatus = when (status.lowercase()) {
        "accepted" -> InvitationStatus.ACCEPTED
        "revoked" -> InvitationStatus.REVOKED
        else -> InvitationStatus.PENDING
    }

    private fun computeInitials(name: String): String {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        return when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.size == 1 -> parts[0].take(2).uppercase()
            else -> "УЗ"
        }
    }
}
