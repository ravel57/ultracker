package ru.ravel.ultracker.access.service

import ru.ravel.ultracker.access.api.CreateProjectRequest
import ru.ravel.ultracker.access.api.ProjectDto
import ru.ravel.ultracker.access.api.ProjectMemberDto
import ru.ravel.ultracker.access.api.UpdateProjectRequest
import ru.ravel.ultracker.access.domain.ProjectEntity
import ru.ravel.ultracker.access.domain.ProjectMemberEntity
import ru.ravel.ultracker.access.domain.ProjectRole
import ru.ravel.ultracker.access.repository.ProjectMemberRepository
import ru.ravel.ultracker.access.repository.ProjectRepository
import ru.ravel.ultracker.access.repository.UserRepository
import ru.ravel.ultracker.access.security.AuthenticatedPrincipal
import ru.ravel.ultracker.common.BadRequestException
import ru.ravel.ultracker.common.ConflictException
import ru.ravel.ultracker.common.NotFoundException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class ProjectService(
    private val projectRepository: ProjectRepository,
    private val projectMemberRepository: ProjectMemberRepository,
    private val userRepository: UserRepository,
    private val accessService: AccessService,
    private val audit: IntegrationAudit
) {

    @Transactional
    fun createProject(
        principal: AuthenticatedPrincipal,
        workspaceId: UUID,
        request: CreateProjectRequest
    ): ProjectDto {
        accessService.requireWorkspaceAdmin(principal, workspaceId)
        val normalizedKey = request.key.trim().uppercase()
        if (projectRepository.existsByWorkspaceIdAndProjectKey(workspaceId, normalizedKey)) {
            throw ConflictException("Project key '$normalizedKey' already exists in workspace")
        }

        val saved = projectRepository.save(
            ProjectEntity(
                workspaceId = workspaceId,
                projectKey = normalizedKey,
                name = request.name.trim(),
                description = request.description.trim(),
                isPrivate = request.isPrivate
            )
        )

        projectMemberRepository.save(
            ProjectMemberEntity(
                projectId = saved.id,
                userId = principal.user.id,
                role = ProjectRole.PROJECT_ADMIN
            )
        )

        audit.record(principal.restChange("create_project", "project", saved.id.toString()))
        return saved.toDto(ProjectRole.PROJECT_ADMIN)
    }

    @Transactional(readOnly = true)
    fun listAccessibleProjects(principal: AuthenticatedPrincipal, workspaceId: UUID): List<ProjectDto> {
        accessService.requireWorkspaceMember(principal, workspaceId)
        return projectRepository.findAllByWorkspaceId(workspaceId)
            .filter { accessService.canAccessProject(principal, it) }
            .mapNotNull { project ->
                val role = accessService.getEffectiveProjectRole(principal.user.id, project) ?: return@mapNotNull null
                project.toDto(role)
            }
            .sortedBy { it.createdAt }
    }

    @Transactional(readOnly = true)
    fun getProject(principal: AuthenticatedPrincipal, projectId: UUID): ProjectDto {
        val project = accessService.requireProjectRead(principal, projectId)
        val role = accessService.getEffectiveProjectRole(principal.user.id, project)
            ?: throw NotFoundException("Project not found")
        return project.toDto(role)
    }

    @Transactional
    fun updateProject(
        principal: AuthenticatedPrincipal,
        projectId: UUID,
        request: UpdateProjectRequest
    ): ProjectDto {
        val project = accessService.requireProjectAdmin(principal, projectId)
        request.name?.let { project.name = it.trim() }
        request.description?.let { project.description = it.trim() }
        request.isPrivate?.let { project.isPrivate = it }
        val saved = projectRepository.save(project)
        audit.record(principal.restChange("update_project", "project", projectId.toString()))
        return saved.toDto(ProjectRole.PROJECT_ADMIN)
    }

    @Transactional(readOnly = true)
    fun listProjectMembers(principal: AuthenticatedPrincipal, projectId: UUID): List<ProjectMemberDto> {
        accessService.requireProjectRead(principal, projectId)
        val entries = projectMemberRepository.findAllByProjectId(projectId)
        val users = userRepository.findAllById(entries.map { it.userId }).associateBy { it.id }

        return entries.mapNotNull { entry ->
            val user = users[entry.userId] ?: return@mapNotNull null
            ProjectMemberDto(
                userId = user.id,
                email = user.email,
                handle = user.handle,
                displayName = user.displayName,
                role = entry.role,
                addedAt = entry.addedAt
            )
        }
    }

    @Transactional
    fun upsertProjectMember(
        principal: AuthenticatedPrincipal,
        projectId: UUID,
        targetUserId: UUID,
        role: ProjectRole
    ): ProjectMemberDto {
        val project = accessService.requireProjectAdmin(principal, projectId)
        if (accessService.getWorkspaceRole(targetUserId, project.workspaceId) == null) {
            throw BadRequestException("Target user is not a member of the project's workspace")
        }

        val existing = projectMemberRepository.findByProjectIdAndUserId(projectId, targetUserId)
        val saved = if (existing != null) {
            existing.role = role
            projectMemberRepository.save(existing)
        } else {
            projectMemberRepository.save(
                ProjectMemberEntity(
                    projectId = projectId,
                    userId = targetUserId,
                    role = role
                )
            )
        }

        val user = userRepository.findById(targetUserId).orElseThrow { NotFoundException("User not found") }
        audit.record(principal.restChange("set_project_member", "project_member", "$projectId/$targetUserId"))
        return ProjectMemberDto(
            userId = user.id,
            email = user.email,
            handle = user.handle,
            displayName = user.displayName,
            role = saved.role,
            addedAt = saved.addedAt
        )
    }

    @Transactional
    fun removeProjectMember(principal: AuthenticatedPrincipal, projectId: UUID, targetUserId: UUID) {
        accessService.requireProjectAdmin(principal, projectId)
        projectMemberRepository.deleteByProjectIdAndUserId(projectId, targetUserId)
        audit.record(principal.restChange("remove_project_member", "project_member", "$projectId/$targetUserId"))
    }

    private fun ProjectEntity.toDto(role: ProjectRole) = ProjectDto(
        id = id,
        workspaceId = workspaceId,
        key = projectKey,
        name = name,
        description = description,
        isPrivate = isPrivate,
        myRole = role,
        createdAt = createdAt
    )
}
