package ru.ravel.ultracker.access.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "users")
class UserEntity(
    @Id
    val id: UUID = UUID.randomUUID(),

    @Column(name = "oidc_sub", nullable = false, unique = true)
    val oidcSub: String,

    @Column(nullable = false, unique = true)
    var email: String,

    @Column(nullable = false, unique = true, length = 64)
    var handle: String,

    @Column(name = "display_name", nullable = false)
    var displayName: String,

    @Column(nullable = false)
    var title: String = "",

    @Column(name = "password_hash", nullable = false)
    var passwordHash: String = "",

    @Column(nullable = false, length = 16)
    var initials: String = "",

    @Column(nullable = false)
    var enabled: Boolean = true,

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now()
)

@Entity
@Table(name = "workspaces")
class WorkspaceEntity(
    @Id
    val id: UUID = UUID.randomUUID(),

    @Column(nullable = false, length = 160)
    var name: String,

    @Column(nullable = false, unique = true, length = 80)
    var slug: String,

    @Column(name = "owner_id", nullable = false)
    var ownerId: UUID,

    @Column(name = "templates_json", nullable = false, columnDefinition = "TEXT")
    var templatesJson: String = "{}",

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now()
)

@Entity
@Table(name = "workspace_members")
class WorkspaceMemberEntity(
    @Id
    val id: UUID = UUID.randomUUID(),

    @Column(name = "workspace_id", nullable = false)
    val workspaceId: UUID,

    @Column(name = "user_id", nullable = false)
    val userId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    var role: WorkspaceRole,

    @Column(name = "joined_at", nullable = false)
    val joinedAt: Instant = Instant.now()
)

@Entity
@Table(name = "workspace_invitations")
class WorkspaceInvitationEntity(
    @Id
    val id: UUID = UUID.randomUUID(),

    @Column(name = "workspace_id", nullable = false)
    val workspaceId: UUID,

    @Column(nullable = false)
    val email: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    val role: WorkspaceRole,

    @Column(nullable = false, unique = true, length = 128)
    val token: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    var status: InvitationStatus = InvitationStatus.PENDING,

    @Column(name = "invited_by_id", nullable = false)
    val invitedById: UUID,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now()
)

@Entity
@Table(name = "projects")
class ProjectEntity(
    @Id
    val id: UUID = UUID.randomUUID(),

    @Column(name = "workspace_id", nullable = false)
    val workspaceId: UUID,

    @Column(name = "project_key", nullable = false, length = 16)
    val projectKey: String,

    @Column(nullable = false, length = 160)
    var name: String,

    @Column(nullable = false, columnDefinition = "TEXT")
    var description: String = "",

    @Column(name = "is_private", nullable = false)
    var isPrivate: Boolean = false,

    @Column(name = "next_issue_number", nullable = false)
    var nextIssueNumber: Int = 1,

    @Column(name = "config_json", nullable = false, columnDefinition = "TEXT")
    var configJson: String = "{}",

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now()
)

@Entity
@Table(name = "project_members")
class ProjectMemberEntity(
    @Id
    val id: UUID = UUID.randomUUID(),

    @Column(name = "project_id", nullable = false)
    val projectId: UUID,

    @Column(name = "user_id", nullable = false)
    val userId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    var role: ProjectRole,

    @Column(name = "added_at", nullable = false)
    val addedAt: Instant = Instant.now()
)
