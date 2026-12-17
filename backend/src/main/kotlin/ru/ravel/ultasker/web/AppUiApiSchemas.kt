package ru.ravel.ultasker.web

import io.swagger.v3.oas.annotations.media.Schema

data class UiStateResponse(
    val currentUser: UiUser?,
    val currentWorkspaceId: String,
    val canAdminWorkspace: Boolean,
    val isWorkspaceOwner: Boolean,
    val users: List<UiUser>,
    val workspaces: List<UiWorkspace>,
    val allWorkspaces: List<UiWorkspace>,
    val projects: List<UiProject>,
    val allProjects: List<UiProject>,
    val issues: List<UiIssue>,
    val links: List<UiIssueLink>,
    val boards: List<UiBoard>,
    val canvases: List<UiCanvas>,
    val notifications: List<UiNotificationView>,
    val tokens: List<UiToken>,
    val invitations: List<UiInvitation> = emptyList()
)

class UiSessionStatusResponse(val authenticated: Boolean, val needsSetup: Boolean, val user: UiUser?, val oidcEnabled: Boolean)
class UiLoginResponse(val ok: Boolean, val user: UiUser?)
class UiLogoutResponse(val ok: Boolean)

class UiErrorResponse(
    val ok: Boolean,
    val error: String?,
    val missingFields: List<UiMissingField>? = null,
    val state: UiStateResponse? = null
)

open class UiStateActionResponse(val ok: Boolean, val state: UiStateResponse)

abstract class UiDataActionResponse<T>(ok: Boolean, state: UiStateResponse, val data: T?) :
    UiStateActionResponse(ok, state)

class UiWorkspaceActionResponse(ok: Boolean, state: UiStateResponse, data: UiWorkspace?) :
    UiDataActionResponse<UiWorkspace>(ok, state, data)

class UiAccountActionResponse(ok: Boolean, state: UiStateResponse, data: UiUser?) :
    UiDataActionResponse<UiUser>(ok, state, data)

class UiIssueActionResponse(ok: Boolean, state: UiStateResponse, data: UiIssue?) :
    UiDataActionResponse<UiIssue>(ok, state, data)

class UiLinkActionResponse(ok: Boolean, state: UiStateResponse, data: UiIssueLink?) :
    UiDataActionResponse<UiIssueLink>(ok, state, data)

class UiBoardActionResponse(ok: Boolean, state: UiStateResponse, data: UiBoard?) :
    UiDataActionResponse<UiBoard>(ok, state, data)

class UiBulkMoveActionResponse(ok: Boolean, state: UiStateResponse, data: UiBulkMoveResult?) :
    UiDataActionResponse<UiBulkMoveResult>(ok, state, data)

class UiBulkIssuesActionResponse(ok: Boolean, state: UiStateResponse, data: UiBulkActionResult?) :
    UiDataActionResponse<UiBulkActionResult>(ok, state, data)

class UiCanvasActionResponse(ok: Boolean, state: UiStateResponse, data: UiCanvas?) :
    UiDataActionResponse<UiCanvas>(ok, state, data)

class UiNodeActionResponse(ok: Boolean, state: UiStateResponse, data: UiCanvasNode?) :
    UiDataActionResponse<UiCanvasNode>(ok, state, data)

class UiEdgeActionResponse(ok: Boolean, state: UiStateResponse, data: UiCanvasEdge?) :
    UiDataActionResponse<UiCanvasEdge>(ok, state, data)

class UiProjectActionResponse(ok: Boolean, state: UiStateResponse, data: UiProject?) :
    UiDataActionResponse<UiProject>(ok, state, data)

class UiTokenActionResponse(ok: Boolean, state: UiStateResponse, data: UiToken?) :
    UiDataActionResponse<UiToken>(ok, state, data)

class UiInvitationActionResponse(ok: Boolean, state: UiStateResponse, data: UiInvitation?) :
    UiDataActionResponse<UiInvitation>(ok, state, data)

class UiInvitationDetailsResponse(val ok: Boolean, val data: UiInvitationDetails? = null, val error: String? = null)

class UiProjectsOrderActionResponse(ok: Boolean, state: UiStateResponse, data: List<UiProject>?) :
    UiDataActionResponse<List<UiProject>>(ok, state, data)

class UiEmptyActionResponse(ok: Boolean, state: UiStateResponse) : UiStateActionResponse(ok, state) {
    @get:Schema(types = ["null"], requiredMode = Schema.RequiredMode.REQUIRED)
    val data: Any? = null
}

// These schemas describe the fixed keys accepted by handlers that receive maps.
class UiSelectWorkspaceRequest(val workspaceId: String)
class UiNameRequest(val name: String)
class UiRoleRequest(@field:Schema(description = "Пустая строка снимает назначенную роль.") val role: String)
class UiWorkspaceAccessRequest(val workspaceId: String, val role: String)
class UiProjectAccessRequest(val projectId: String, val role: String)
class UiCommentRequest(val text: String, val replyToId: String? = null)
class UiLinkRequest(val targetIssueId: String, val linkTypeId: String)
class UiReorderColumnsRequest(val fromColId: String, val toColId: String)
class UiReorderCardRequest(
    val colId: String,
    val issueId: String,
    @field:Schema(description = "Карточка, относительно которой меняется порядок.")
    val targetIssueId: String? = null,
    @field:Schema(description = "Позиция относительно целевой карточки.", allowableValues = ["before", "after"])
    val placement: String? = null,
    @field:Schema(description = "Смещение для существующих клиентов.", allowableValues = ["-1", "1"])
    val dir: Int? = null
)

class UiCreateCanvasRequest(val projectId: String, val name: String? = null)
class UiCreateEdgeRequest(val source: String, val target: String, val label: String? = null)
class UiUpdateEdgeRequest(val label: String? = null, val promoteLinkTypeId: String? = null)
class UiProjectUpdateRequest(
    val name: String? = null,
    val description: String? = null,
    val isPrivate: Boolean? = null,
    val slug: String? = null
)
class UiCreateFieldRequest(
    val name: String,
    val description: String? = null,
    val type: String? = null,
    val required: Boolean = false,
    val applicableTypeIds: List<String>? = null,
    val defaultValue: Any? = null,
    @field:Schema(description = "Названия вариантов через запятую.")
    val optionsRaw: String? = null,
    @field:Schema(description = "Поле-источник для автовычисляемого поля (title, description, key, tags).")
    val sourceField: String? = null,
    @field:Schema(description = "Регулярное выражение для автовычисляемого поля.")
    val pattern: String? = null,
    @field:Schema(description = "Индекс группы захвата RegExp (по умолчанию 1).")
    val groupIndex: Int? = null,
    @field:Schema(description = "Значение по умолчанию, если RegExp не совпал.")
    val fallbackValue: String? = null
)
class UiNameAndColorRequest(val name: String, val color: String? = null)
class UiProjectPrivacyRequest(val isPrivate: Boolean)
class UiCreateTokenRequest(
    val name: String? = null,
    @field:Schema(allowableValues = ["REST API", "MCP"])
    val channel: String = "REST API",
    @field:Schema(allowableValues = ["read_only", "scoped_workspace", "admin"])
    val profile: String = "scoped_workspace",
    @field:Schema(minimum = "1", maximum = "365")
    val expiresInDays: Int = 30,
    val projectIds: List<String>? = null
)
class UiCreateProjectRequest(
    val templateId: String,
    val name: String,
    val key: String,
    val description: String? = null,
    val isPrivate: Boolean = false,
    val slug: String? = null
)

class UiReorderProjectsRequest(val projectIds: List<String>)
class UiCreateInvitationRequest(val email: String, val role: String = "member", val expiresInDays: Int = 7)
class UiTransferOwnershipRequest(val newOwnerUserId: String)

class UiIssuePatch(
    val title: String? = null,
    val description: String? = null,
    val typeId: String? = null,
    val statusId: String? = null,
    val priorityId: String? = null,
    val requesterId: String? = null,
    @field:Schema(description = "Передайте null, чтобы снять назначение.")
    val assigneeId: String? = null,
    @field:Schema(description = "Передайте null, чтобы очистить срок.")
    val dueDate: String? = null,
    @field:Schema(description = "Передайте null, чтобы убрать родительскую задачу.")
    val parentId: String? = null,
    val archived: Boolean? = null,
    val tags: List<String>? = null,
    @field:Schema(description = "HEX-цвет полоски карточки (#RRGGBB) или null.")
    val cardColor: String? = null
)
