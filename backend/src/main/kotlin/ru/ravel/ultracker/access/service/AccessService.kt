package ru.ravel.ultracker.access.service

import ru.ravel.ultracker.access.domain.ProjectEntity
import ru.ravel.ultracker.access.domain.ProjectRole
import ru.ravel.ultracker.access.domain.WorkspaceRole
import ru.ravel.ultracker.access.repository.ProjectMemberRepository
import ru.ravel.ultracker.access.repository.ProjectRepository
import ru.ravel.ultracker.access.repository.WorkspaceMemberRepository
import ru.ravel.ultracker.access.security.AuthenticatedPrincipal
import ru.ravel.ultracker.common.ForbiddenException
import ru.ravel.ultracker.common.NotFoundException
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class AccessService(
    private val workspaceMemberRepository: WorkspaceMemberRepository,
    private val projectRepository: ProjectRepository,
    private val projectMemberRepository: ProjectMemberRepository
) {

    fun isWorkspaceAllowedByToken(principal: AuthenticatedPrincipal, workspaceId: UUID): Boolean {
        val scoped = principal.allowedWorkspaceIds ?: return true
        return workspaceId in scoped
    }

    fun getWorkspaceRole(userId: UUID, workspaceId: UUID): WorkspaceRole? =
        workspaceMemberRepository.findByWorkspaceIdAndUserId(workspaceId, userId)?.role

    fun requireWorkspaceMember(principal: AuthenticatedPrincipal, workspaceId: UUID): WorkspaceRole {
        if (!isWorkspaceAllowedByToken(principal, workspaceId)) {
            throw NotFoundException("Workspace not found")
        }
        return getWorkspaceRole(principal.user.id, workspaceId)
            ?: throw NotFoundException("Workspace not found")
    }

    fun requireWorkspaceAdmin(principal: AuthenticatedPrincipal, workspaceId: UUID): WorkspaceRole {
        val role = requireWorkspaceMember(principal, workspaceId)
        if (principal.allowedProjectIds != null) throw ForbiddenException("Workspace-level token required")
        if (role != WorkspaceRole.WORKSPACE_OWNER && role != WorkspaceRole.WORKSPACE_ADMIN) {
            throw ForbiddenException("Workspace administrator role required")
        }
        return role
    }

    fun requireWorkspaceOwner(principal: AuthenticatedPrincipal, workspaceId: UUID) {
        val role = requireWorkspaceMember(principal, workspaceId)
        if (principal.allowedProjectIds != null || role != WorkspaceRole.WORKSPACE_OWNER) {
            throw ForbiddenException("Workspace owner role required")
        }
    }

    fun getEffectiveProjectRole(userId: UUID, project: ProjectEntity): ProjectRole? {
        val wsRole = getWorkspaceRole(userId, project.workspaceId) ?: return null
        val explicit = projectMemberRepository.findByProjectIdAndUserId(project.id, userId)?.role

        if (project.isPrivate) {
            if (wsRole == WorkspaceRole.WORKSPACE_OWNER) return ProjectRole.PROJECT_ADMIN
            return explicit
        }

        if (explicit != null) return explicit

        return when (wsRole) {
            WorkspaceRole.WORKSPACE_OWNER, WorkspaceRole.WORKSPACE_ADMIN -> ProjectRole.PROJECT_ADMIN
            WorkspaceRole.MEMBER -> ProjectRole.MEMBER
            WorkspaceRole.VIEWER -> ProjectRole.VIEWER
        }
    }

    fun canAccessProject(principal: AuthenticatedPrincipal, project: ProjectEntity): Boolean {
        if (principal.allowedProjectIds?.contains(project.id) == false || !isWorkspaceAllowedByToken(principal, project.workspaceId)) return false
        return getEffectiveProjectRole(principal.user.id, project) != null
    }

    fun requireProjectRead(principal: AuthenticatedPrincipal, projectId: UUID): ProjectEntity {
        val project = projectRepository.findById(projectId).orElseThrow { NotFoundException("Project not found") }
        if (!canAccessProject(principal, project)) {
            // Do not leak private or foreign-workspace project existence on direct ID lookup
            throw NotFoundException("Project not found")
        }
        return project
    }

    fun requireProjectWrite(principal: AuthenticatedPrincipal, projectId: UUID): ProjectEntity {
        val project = requireProjectRead(principal, projectId)
        val role = getEffectiveProjectRole(principal.user.id, project)
        if (role != ProjectRole.PROJECT_ADMIN && role != ProjectRole.MEMBER) {
            throw ForbiddenException("Project write permission required")
        }
        return project
    }

    fun requireProjectAdmin(principal: AuthenticatedPrincipal, projectId: UUID): ProjectEntity {
        val project = requireProjectRead(principal, projectId)
        if (principal.integrationId != null &&
            requireWorkspaceMember(principal, project.workspaceId) !in setOf(WorkspaceRole.WORKSPACE_OWNER, WorkspaceRole.WORKSPACE_ADMIN)) {
            throw ForbiddenException("Workspace administrator role required")
        }
        val role = getEffectiveProjectRole(principal.user.id, project)
        if (role != ProjectRole.PROJECT_ADMIN) {
            throw ForbiddenException("Project administrator role required")
        }
        return project
    }

    fun canAssignUserToProject(targetUserId: UUID, project: ProjectEntity): Boolean =
        getEffectiveProjectRole(targetUserId, project) != null
}
