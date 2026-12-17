package ru.ravel.ultasker.access.repository

import ru.ravel.ultasker.access.domain.ProjectEntity
import ru.ravel.ultasker.access.domain.ProjectMemberEntity
import ru.ravel.ultasker.access.domain.UserEntity
import ru.ravel.ultasker.access.domain.WorkspaceEntity
import ru.ravel.ultasker.access.domain.WorkspaceInvitationEntity
import ru.ravel.ultasker.access.domain.WorkspaceMemberEntity
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface UserRepository : JpaRepository<UserEntity, UUID> {
    fun findByOidcSub(oidcSub: String): UserEntity?
    fun findByEmailIgnoreCase(email: String): UserEntity?
    fun existsByHandleIgnoreCase(handle: String): Boolean
}

interface WorkspaceRepository : JpaRepository<WorkspaceEntity, UUID> {
    fun findBySlug(slug: String): WorkspaceEntity?
    fun existsBySlug(slug: String): Boolean
}

interface WorkspaceMemberRepository : JpaRepository<WorkspaceMemberEntity, UUID> {
    fun findByWorkspaceIdAndUserId(workspaceId: UUID, userId: UUID): WorkspaceMemberEntity?
    fun findAllByUserId(userId: UUID): List<WorkspaceMemberEntity>
    fun findAllByWorkspaceId(workspaceId: UUID): List<WorkspaceMemberEntity>
}

interface WorkspaceInvitationRepository : JpaRepository<WorkspaceInvitationEntity, UUID> {
    fun findByToken(token: String): WorkspaceInvitationEntity?
    fun findAllByWorkspaceId(workspaceId: UUID): List<WorkspaceInvitationEntity>
}

interface ProjectRepository : JpaRepository<ProjectEntity, UUID> {
    fun findAllByWorkspaceId(workspaceId: UUID): List<ProjectEntity>
    fun existsByWorkspaceIdAndProjectKey(workspaceId: UUID, projectKey: String): Boolean
}

interface ProjectMemberRepository : JpaRepository<ProjectMemberEntity, UUID> {
    fun findByProjectIdAndUserId(projectId: UUID, userId: UUID): ProjectMemberEntity?
    fun findAllByProjectId(projectId: UUID): List<ProjectMemberEntity>
    fun deleteByProjectIdAndUserId(projectId: UUID, userId: UUID)
}
