package ru.ravel.ultracker.access.api

import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import ru.ravel.ultracker.access.security.CurrentUserService
import ru.ravel.ultracker.access.service.ProjectService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import ru.ravel.ultracker.web.UiWorkspaceStore
import java.util.UUID

@Tag(name = "Public Projects v1", description = "Публичный REST API v1 для проектов и прав доступа (Bearer JWT)")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping("/api/v1")
class ProjectEndpoints(
    private val currentUser: CurrentUserService,
    private val projectService: ProjectService,
    private val store: UiWorkspaceStore
) {

    @GetMapping("/workspaces/{workspaceId}/projects")
    fun listByWorkspace(@PathVariable workspaceId: UUID): List<ProjectDto> =
        projectService.listAccessibleProjects(currentUser.requireCurrentPrincipal(), workspaceId)

    @PostMapping("/workspaces/{workspaceId}/projects")
    @ResponseStatus(HttpStatus.CREATED)
    fun createInWorkspace(
        @PathVariable workspaceId: UUID,
        @Valid @RequestBody body: CreateProjectRequest
    ): ProjectDto =
        store.refreshAfterExternalMutation {
            projectService.createProject(currentUser.requireCurrentPrincipal(), workspaceId, body)
        }

    @GetMapping("/projects/{projectId}")
    fun getOne(@PathVariable projectId: UUID): ProjectDto =
        projectService.getProject(currentUser.requireCurrentPrincipal(), projectId)

    @PatchMapping("/projects/{projectId}")
    fun updateOne(
        @PathVariable projectId: UUID,
        @Valid @RequestBody body: UpdateProjectRequest
    ): ProjectDto =
        store.refreshAfterExternalMutation {
            projectService.updateProject(currentUser.requireCurrentPrincipal(), projectId, body)
        }

    @GetMapping("/projects/{projectId}/members")
    fun members(@PathVariable projectId: UUID): List<ProjectMemberDto> =
        projectService.listProjectMembers(currentUser.requireCurrentPrincipal(), projectId)

    @PutMapping("/projects/{projectId}/members/{userId}")
    fun setMemberRole(
        @PathVariable projectId: UUID,
        @PathVariable userId: UUID,
        @Valid @RequestBody body: UpsertProjectMemberRequest
    ): ProjectMemberDto =
        store.refreshAfterExternalMutation {
            projectService.upsertProjectMember(currentUser.requireCurrentPrincipal(), projectId, userId, body.role)
        }

    @DeleteMapping("/projects/{projectId}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun removeMember(
        @PathVariable projectId: UUID,
        @PathVariable userId: UUID
    ) {
        store.refreshAfterExternalMutation {
            projectService.removeProjectMember(currentUser.requireCurrentPrincipal(), projectId, userId)
        }
    }
}
