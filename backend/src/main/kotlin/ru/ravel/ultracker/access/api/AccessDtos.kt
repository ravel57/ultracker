package ru.ravel.ultracker.access.api

import ru.ravel.ultracker.access.domain.InvitationStatus
import ru.ravel.ultracker.access.domain.ProjectRole
import ru.ravel.ultracker.access.domain.WorkspaceRole
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class UserProfileDto(
    val id: UUID,
    val email: String,
    val handle: String,
    val displayName: String,
    val title: String
)

data class BootstrapWorkspaceRequest(
    @field:NotBlank
    @field:Size(max = 160)
    val workspaceName: String,
    @field:NotBlank
    @field:Pattern(regexp = "^[a-z0-9-]+$", message = "Slug must contain lowercase letters, digits, or hyphens")
    @field:Size(min = 2, max = 80)
    val slug: String
)

data class CreateWorkspaceRequest(
    @field:NotBlank
    @field:Size(max = 160)
    val name: String,
    @field:NotBlank
    @field:Pattern(regexp = "^[a-z0-9-]+$", message = "Slug must contain lowercase letters, digits, or hyphens")
    @field:Size(min = 2, max = 80)
    val slug: String
)

data class WorkspaceDto(
    val id: UUID,
    val name: String,
    val slug: String,
    val ownerId: UUID,
    val myRole: WorkspaceRole,
    val createdAt: Instant
)

data class WorkspaceMemberDto(
    val userId: UUID,
    val email: String,
    val handle: String,
    val displayName: String,
    val role: WorkspaceRole,
    val joinedAt: Instant
)

data class UpdateWorkspaceMemberRoleRequest(
    val role: WorkspaceRole
)

data class TransferOwnershipRequest(
    val newOwnerUserId: UUID
)

data class CreateInvitationRequest(
    @field:NotBlank
    @field:Email
    val email: String,
    val role: WorkspaceRole = WorkspaceRole.MEMBER
)

data class InvitationDto(
    val id: UUID,
    val workspaceId: UUID,
    val email: String,
    val role: WorkspaceRole,
    val token: String,
    val status: InvitationStatus,
    val expiresAt: Instant,
    val createdAt: Instant
)

data class CreateProjectRequest(
    @field:NotBlank
    @field:Pattern(regexp = "^[A-Z][A-Z0-9]{1,15}$", message = "Key must be 2-16 uppercase alphanumeric chars")
    val key: String,
    @field:NotBlank
    @field:Size(max = 160)
    val name: String,
    val description: String = "",
    val isPrivate: Boolean = false
)

data class UpdateProjectRequest(
    @field:Size(max = 160)
    val name: String? = null,
    val description: String? = null,
    val isPrivate: Boolean? = null
)

data class ProjectDto(
    val id: UUID,
    val workspaceId: UUID,
    val key: String,
    val name: String,
    val description: String,
    val isPrivate: Boolean,
    val myRole: ProjectRole,
    val createdAt: Instant
)

data class UpsertProjectMemberRequest(
    val role: ProjectRole
)

data class ProjectMemberDto(
    val userId: UUID,
    val email: String,
    val handle: String,
    val displayName: String,
    val role: ProjectRole,
    val addedAt: Instant
)
