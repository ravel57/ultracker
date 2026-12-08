package ru.ravel.ultracker.access.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import ru.ravel.ultracker.access.api.IssueDto
import ru.ravel.ultracker.access.api.IssuePage
import ru.ravel.ultracker.access.repository.ProjectRepository
import ru.ravel.ultracker.access.repository.WorkspaceMemberRepository
import ru.ravel.ultracker.access.security.AuthenticatedPrincipal
import ru.ravel.ultracker.common.BadRequestException
import ru.ravel.ultracker.common.NotFoundException
import ru.ravel.ultracker.web.IssueEntity
import ru.ravel.ultracker.web.IssueEntityRepository
import ru.ravel.ultracker.web.IssueSearch
import ru.ravel.ultracker.web.IssueSearchCriteria
import ru.ravel.ultracker.web.UiWorkspaceStore
import java.util.UUID

@Service
@Transactional(readOnly = true)
class IssueReadService(
    private val issues: IssueEntityRepository,
    private val projects: ProjectRepository,
    private val workspaceMembers: WorkspaceMemberRepository,
    private val access: AccessService,
    private val search: IssueSearch,
    private val store: UiWorkspaceStore
) {
    fun list(
        principal: AuthenticatedPrincipal,
        workspaceId: UUID?,
        projectId: UUID?,
        criteria: IssueSearchCriteria,
        page: Int,
        size: Int
    ): IssuePage {
        if (page < 0 || size !in 1..100 || page.toLong() * size > Int.MAX_VALUE) {
            throw BadRequestException("Invalid page or size")
        }

        val workspaceIds = if (workspaceId != null) {
            access.requireWorkspaceMember(principal, workspaceId)
            listOf(workspaceId)
        } else {
            workspaceMembers.findAllByUserId(principal.user.id)
                .map { it.workspaceId }
                .filter { access.isWorkspaceAllowedByToken(principal, it) }
        }

        val projectIds = if (projectId != null) {
            val project = access.requireProjectRead(principal, projectId)
            if (project.workspaceId !in workspaceIds) throw NotFoundException("Project not found")
            listOf(project.id)
        } else {
            workspaceIds.flatMap(projects::findAllByWorkspaceId)
                .filter { access.canAccessProject(principal, it) }
                .map { it.id }
        }

        val results = search.find(projectIds, criteria, page.toLong() * size, size)
        val byId = issues.findAllById(results.ids).associateBy { it.id }
        return IssuePage(results.ids.mapNotNull { byId[it]?.toDto() }, page, size, results.total, results.totalPages(size))
    }

    fun get(principal: AuthenticatedPrincipal, issueId: String): IssueDto {
        val issue = issues.findById(issueId).orElseThrow { NotFoundException("Issue not found") }
        val project = projects.findById(issue.projectId).orElseThrow { NotFoundException("Issue not found") }
        if (!access.canAccessProject(principal, project)) throw NotFoundException("Issue not found")
        return issue.toDto()
    }

    fun requireWrite(principal: AuthenticatedPrincipal, issueId: String) {
        val issue = issues.findById(issueId).orElseThrow { NotFoundException("Issue not found") }
        access.requireProjectWrite(principal, issue.projectId)
    }

    private fun IssueEntity.toDto(): IssueDto {
        val issue = store.getIssueById(id)
        return IssueDto(
            id = id,
            key = issueKey,
            projectId = projectId,
            workspaceId = workspaceId,
            title = title,
            description = description,
            typeId = typeId,
            statusId = statusId,
            priorityId = priorityId,
            requesterId = requesterId,
            authorId = authorId,
            assigneeId = assigneeId,
            dueDate = dueDate,
            parentId = parentId,
            archived = archived,
            createdAt = createdAt,
            updatedAt = updatedAt,
            tags = issue?.tags?.toList().orEmpty(),
            customFields = issue?.customFields?.toMap().orEmpty()
        )
    }
}
