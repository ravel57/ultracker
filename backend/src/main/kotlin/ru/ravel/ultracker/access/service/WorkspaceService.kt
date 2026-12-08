package ru.ravel.ultracker.access.service

import ru.ravel.ultracker.access.api.BootstrapWorkspaceRequest
import ru.ravel.ultracker.access.api.CreateInvitationRequest
import ru.ravel.ultracker.access.api.CreateWorkspaceRequest
import ru.ravel.ultracker.access.api.InvitationDto
import ru.ravel.ultracker.access.api.WorkspaceDto
import ru.ravel.ultracker.access.api.WorkspaceMemberDto
import ru.ravel.ultracker.access.domain.InvitationStatus
import ru.ravel.ultracker.access.domain.WorkspaceEntity
import ru.ravel.ultracker.access.domain.WorkspaceInvitationEntity
import ru.ravel.ultracker.access.domain.WorkspaceMemberEntity
import ru.ravel.ultracker.access.domain.WorkspaceRole
import ru.ravel.ultracker.access.repository.UserRepository
import ru.ravel.ultracker.access.repository.WorkspaceInvitationRepository
import ru.ravel.ultracker.access.repository.WorkspaceMemberRepository
import ru.ravel.ultracker.access.repository.WorkspaceRepository
import ru.ravel.ultracker.access.security.AuthenticatedPrincipal
import ru.ravel.ultracker.common.BadRequestException
import ru.ravel.ultracker.common.ConflictException
import ru.ravel.ultracker.common.ForbiddenException
import ru.ravel.ultracker.common.NotFoundException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

@Service
class WorkspaceService(
    private val workspaceRepository: WorkspaceRepository,
    private val workspaceMemberRepository: WorkspaceMemberRepository,
    private val invitationRepository: WorkspaceInvitationRepository,
    private val userRepository: UserRepository,
    private val accessService: AccessService,
    private val audit: IntegrationAudit
) {

    private val random = SecureRandom()

    @Transactional
    fun bootstrapInitialWorkspace(
        principal: AuthenticatedPrincipal,
        request: BootstrapWorkspaceRequest
    ): WorkspaceDto {
        if (principal.allowedWorkspaceIds != null) throw ForbiddenException("Scoped token cannot bootstrap a workspace")
        if (workspaceRepository.count() > 0) {
            throw ConflictException("Initial workspace is already configured")
        }
        return createWorkspaceInternal(principal, request.workspaceName.trim(), request.slug.trim().lowercase())
    }

    @Transactional
    fun createWorkspace(
        principal: AuthenticatedPrincipal,
        request: CreateWorkspaceRequest
    ): WorkspaceDto {
        if (principal.allowedWorkspaceIds != null) {
            throw ForbiddenException("Scoped integration token cannot create new workspaces")
        }
        return createWorkspaceInternal(principal, request.name.trim(), request.slug.trim().lowercase())
    }

    private fun createWorkspaceInternal(
        principal: AuthenticatedPrincipal,
        name: String,
        slug: String
    ): WorkspaceDto {
        if (workspaceRepository.existsBySlug(slug)) {
            throw ConflictException("Workspace slug '$slug' is already taken")
        }

        val saved = workspaceRepository.save(
            WorkspaceEntity(
                name = name,
                slug = slug,
                ownerId = principal.user.id
            )
        )
        workspaceMemberRepository.save(
            WorkspaceMemberEntity(
                workspaceId = saved.id,
                userId = principal.user.id,
                role = WorkspaceRole.WORKSPACE_OWNER
            )
        )
        audit.record(principal.restChange("create_workspace", "workspace", saved.id.toString()))
        return saved.toDto(WorkspaceRole.WORKSPACE_OWNER)
    }

    @Transactional(readOnly = true)
    fun listAccessibleWorkspaces(principal: AuthenticatedPrincipal): List<WorkspaceDto> {
        val memberships = workspaceMemberRepository.findAllByUserId(principal.user.id)
            .filter { accessService.isWorkspaceAllowedByToken(principal, it.workspaceId) }
        val wsById = workspaceRepository.findAllById(memberships.map { it.workspaceId }).associateBy { it.id }

        return memberships.mapNotNull { m ->
            wsById[m.workspaceId]?.toDto(m.role)
        }.sortedBy { it.createdAt }
    }

    @Transactional(readOnly = true)
    fun getWorkspace(principal: AuthenticatedPrincipal, workspaceId: UUID): WorkspaceDto {
        val role = accessService.requireWorkspaceMember(principal, workspaceId)
        val ws = workspaceRepository.findById(workspaceId).orElseThrow { NotFoundException("Workspace not found") }
        return ws.toDto(role)
    }

    @Transactional(readOnly = true)
    fun listMembers(principal: AuthenticatedPrincipal, workspaceId: UUID): List<WorkspaceMemberDto> {
        accessService.requireWorkspaceMember(principal, workspaceId)
        val members = workspaceMemberRepository.findAllByWorkspaceId(workspaceId)
        val usersById = userRepository.findAllById(members.map { it.userId }).associateBy { it.id }

        return members.mapNotNull { m ->
            val u = usersById[m.userId] ?: return@mapNotNull null
            WorkspaceMemberDto(
                userId = u.id,
                email = u.email,
                handle = u.handle,
                displayName = u.displayName,
                role = m.role,
                joinedAt = m.joinedAt
            )
        }.sortedBy { it.joinedAt }
    }

    @Transactional
    fun updateMemberRole(
        principal: AuthenticatedPrincipal,
        workspaceId: UUID,
        targetUserId: UUID,
        newRole: WorkspaceRole
    ): WorkspaceMemberDto {
        val actorRole = accessService.requireWorkspaceAdmin(principal, workspaceId)
        if (newRole == WorkspaceRole.WORKSPACE_OWNER) {
            throw BadRequestException("Use ownership transfer endpoint to change workspace owner")
        }
        if (newRole == WorkspaceRole.WORKSPACE_ADMIN && actorRole != WorkspaceRole.WORKSPACE_OWNER) {
            throw ForbiddenException("Only workspace owner can assign workspace administrators")
        }

        val member = workspaceMemberRepository.findByWorkspaceIdAndUserId(workspaceId, targetUserId)
            ?: throw NotFoundException("Workspace member not found")
        if (member.role == WorkspaceRole.WORKSPACE_OWNER) {
            throw BadRequestException("Cannot demote workspace owner directly")
        }
        if (member.role == WorkspaceRole.WORKSPACE_ADMIN && actorRole != WorkspaceRole.WORKSPACE_OWNER) {
            throw ForbiddenException("Only workspace owner can modify administrator roles")
        }

        member.role = newRole
        workspaceMemberRepository.save(member)

        val user = userRepository.findById(targetUserId).orElseThrow { NotFoundException("User not found") }
        audit.record(principal.restChange("set_workspace_member", "workspace_member", "$workspaceId/$targetUserId"))
        return WorkspaceMemberDto(
            userId = user.id,
            email = user.email,
            handle = user.handle,
            displayName = user.displayName,
            role = member.role,
            joinedAt = member.joinedAt
        )
    }

    @Transactional
    fun transferOwnership(
        principal: AuthenticatedPrincipal,
        workspaceId: UUID,
        newOwnerUserId: UUID
    ): WorkspaceDto {
        accessService.requireWorkspaceOwner(principal, workspaceId)
        val ws = workspaceRepository.findById(workspaceId).orElseThrow { NotFoundException("Workspace not found") }
        val newOwnerMember = workspaceMemberRepository.findByWorkspaceIdAndUserId(workspaceId, newOwnerUserId)
            ?: throw BadRequestException("Target user must already be a member of the workspace")
        val currentOwnerMember = workspaceMemberRepository.findByWorkspaceIdAndUserId(workspaceId, principal.user.id)
            ?: throw NotFoundException("Current owner membership not found")

        currentOwnerMember.role = WorkspaceRole.WORKSPACE_ADMIN
        newOwnerMember.role = WorkspaceRole.WORKSPACE_OWNER
        ws.ownerId = newOwnerUserId

        workspaceMemberRepository.save(currentOwnerMember)
        workspaceMemberRepository.save(newOwnerMember)
        workspaceRepository.save(ws)

        audit.record(principal.restChange("transfer_workspace_ownership", "workspace", workspaceId.toString()))
        return ws.toDto(WorkspaceRole.WORKSPACE_ADMIN)
    }

    @Transactional
    fun createInvitation(
        principal: AuthenticatedPrincipal,
        workspaceId: UUID,
        request: CreateInvitationRequest
    ): InvitationDto {
        val actorRole = accessService.requireWorkspaceAdmin(principal, workspaceId)
        if (request.role == WorkspaceRole.WORKSPACE_OWNER) {
            throw BadRequestException("Cannot invite directly as workspace owner")
        }
        if (request.role == WorkspaceRole.WORKSPACE_ADMIN && actorRole != WorkspaceRole.WORKSPACE_OWNER) {
            throw ForbiddenException("Only workspace owner can invite workspace administrators")
        }

        val rawBytes = ByteArray(24)
        random.nextBytes(rawBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(rawBytes)

        val saved = invitationRepository.save(
            WorkspaceInvitationEntity(
                workspaceId = workspaceId,
                email = request.email.trim().lowercase(),
                role = request.role,
                token = token,
                status = InvitationStatus.PENDING,
                invitedById = principal.user.id,
                expiresAt = Instant.now().plus(7, ChronoUnit.DAYS)
            )
        )
        audit.record(principal.restChange("create_invitation", "invitation", saved.id.toString()))
        return saved.toDto()
    }

    @Transactional(readOnly = true)
    fun listInvitations(principal: AuthenticatedPrincipal, workspaceId: UUID): List<InvitationDto> {
        accessService.requireWorkspaceAdmin(principal, workspaceId)
        return invitationRepository.findAllByWorkspaceId(workspaceId).map { it.toDto() }
    }

    @Transactional
    fun acceptInvitation(principal: AuthenticatedPrincipal, token: String): WorkspaceDto {
        val invitation = invitationRepository.findByToken(token)
            ?: throw NotFoundException("Invitation not found")

        if (!accessService.isWorkspaceAllowedByToken(principal, invitation.workspaceId)) throw NotFoundException("Invitation not found")
        if (invitation.status != InvitationStatus.PENDING) {
            throw ConflictException("Invitation is no longer active")
        }
        if (invitation.expiresAt.isBefore(Instant.now())) {
            throw BadRequestException("Invitation has expired")
        }
        if (!invitation.email.equals(principal.user.email, ignoreCase = true)) {
            throw ForbiddenException("Invitation belongs to a different email address")
        }

        val existing = workspaceMemberRepository.findByWorkspaceIdAndUserId(invitation.workspaceId, principal.user.id)
        val effectiveRole = if (existing != null) {
            existing.role
        } else {
            workspaceMemberRepository.save(
                WorkspaceMemberEntity(
                    workspaceId = invitation.workspaceId,
                    userId = principal.user.id,
                    role = invitation.role
                )
            )
            invitation.role
        }

        invitation.status = InvitationStatus.ACCEPTED
        invitationRepository.save(invitation)

        val ws = workspaceRepository.findById(invitation.workspaceId)
            .orElseThrow { NotFoundException("Workspace not found") }
        audit.record(principal.restChange("accept_invitation", "invitation", invitation.id.toString()))
        return ws.toDto(effectiveRole)
    }

    private fun WorkspaceEntity.toDto(role: WorkspaceRole) = WorkspaceDto(
        id = id,
        name = name,
        slug = slug,
        ownerId = ownerId,
        myRole = role,
        createdAt = createdAt
    )

    private fun WorkspaceInvitationEntity.toDto() = InvitationDto(
        id = id,
        workspaceId = workspaceId,
        email = email,
        role = role,
        token = token,
        status = status,
        expiresAt = expiresAt,
        createdAt = createdAt
    )
}
