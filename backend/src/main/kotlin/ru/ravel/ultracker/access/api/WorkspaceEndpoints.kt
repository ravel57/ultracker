package ru.ravel.ultracker.access.api

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import ru.ravel.ultracker.access.security.CurrentUserService
import ru.ravel.ultracker.access.service.WorkspaceService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import ru.ravel.ultracker.web.UiWorkspaceStore
import java.util.UUID

@Tag(name = "Public Workspaces v1", description = "Публичный REST API v1 для пространств, участников и приглашений (Bearer JWT)")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping("/api/v1")
class WorkspaceEndpoints(
    private val currentUser: CurrentUserService,
    private val workspaces: WorkspaceService,
    private val store: UiWorkspaceStore
) {

    @Operation(summary = "Профиль текущего пользователя")
    @ApiResponse(responseCode = "200", description = "Профиль пользователя", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "Требуется действующий Bearer-токен")
    @GetMapping("/me")
    fun currentProfile(): UserProfileDto {
        val u = currentUser.requireCurrentPrincipal().user
        return UserProfileDto(u.id, u.email, u.handle, u.displayName, u.title)
    }

    @PostMapping("/bootstrap")
    @ResponseStatus(HttpStatus.CREATED)
    fun initFirstWorkspace(@Valid @RequestBody body: BootstrapWorkspaceRequest): WorkspaceDto =
        store.refreshAfterExternalMutation {
            workspaces.bootstrapInitialWorkspace(currentUser.requireCurrentPrincipal(), body)
        }

    @GetMapping("/workspaces")
    fun allWorkspaces(): List<WorkspaceDto> =
        workspaces.listAccessibleWorkspaces(currentUser.requireCurrentPrincipal())

    @PostMapping("/workspaces")
    @ResponseStatus(HttpStatus.CREATED)
    fun addWorkspace(@Valid @RequestBody body: CreateWorkspaceRequest): WorkspaceDto =
        store.refreshAfterExternalMutation {
            workspaces.createWorkspace(currentUser.requireCurrentPrincipal(), body)
        }

    @GetMapping("/workspaces/{workspaceId}")
    fun workspaceById(@PathVariable workspaceId: UUID): WorkspaceDto =
        workspaces.getWorkspace(currentUser.requireCurrentPrincipal(), workspaceId)

    @GetMapping("/workspaces/{workspaceId}/members")
    fun workspaceMembers(@PathVariable workspaceId: UUID): List<WorkspaceMemberDto> =
        workspaces.listMembers(currentUser.requireCurrentPrincipal(), workspaceId)

    @PatchMapping("/workspaces/{workspaceId}/members/{userId}")
    fun changeMemberRole(
        @PathVariable workspaceId: UUID,
        @PathVariable userId: UUID,
        @Valid @RequestBody body: UpdateWorkspaceMemberRoleRequest
    ): WorkspaceMemberDto =
        store.refreshAfterExternalMutation {
            workspaces.updateMemberRole(currentUser.requireCurrentPrincipal(), workspaceId, userId, body.role)
        }

    @PostMapping("/workspaces/{workspaceId}/transfer-ownership")
    fun transferOwner(
        @PathVariable workspaceId: UUID,
        @Valid @RequestBody body: TransferOwnershipRequest
    ): WorkspaceDto =
        store.refreshAfterExternalMutation {
            workspaces.transferOwnership(currentUser.requireCurrentPrincipal(), workspaceId, body.newOwnerUserId)
        }

    @PostMapping("/workspaces/{workspaceId}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    fun inviteUser(
        @PathVariable workspaceId: UUID,
        @Valid @RequestBody body: CreateInvitationRequest
    ): InvitationDto =
        store.refreshAfterExternalMutation {
            workspaces.createInvitation(currentUser.requireCurrentPrincipal(), workspaceId, body)
        }

    @GetMapping("/workspaces/{workspaceId}/invitations")
    fun listWorkspaceInvitations(@PathVariable workspaceId: UUID): List<InvitationDto> =
        workspaces.listInvitations(currentUser.requireCurrentPrincipal(), workspaceId)

    @PostMapping("/invitations/{token}/accept")
    fun acceptInvite(@PathVariable token: String): WorkspaceDto =
        store.refreshAfterExternalMutation {
            workspaces.acceptInvitation(currentUser.requireCurrentPrincipal(), token)
        }
}
